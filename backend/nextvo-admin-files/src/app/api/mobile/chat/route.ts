import { randomUUID } from "node:crypto";
import { z } from "zod";
import { supabaseSink } from "@/lib/server/ai/usage";
import { NO_STORE, json, requireMobileAdmin, type MobileContext } from "@/lib/server/mobile/auth";
import { parseMobileBody } from "@/lib/server/mobile/validation";
import {
  chatTurnDecision,
  isMissingKeyColumn,
  isUniqueViolation,
  type StoredChatReply,
} from "@/lib/server/zenitsu/chat-idempotency";
import { converse } from "@/lib/server/zenitsu/conversation";
import { deriveTitle, isUuid, loadRecentTurns } from "@/lib/server/zenitsu/history";
import { loadMemories, memoryPromptBlock } from "@/lib/server/zenitsu/memory";
import { loadZenitsuSettings } from "@/lib/zenitsu-settings";

/**
 * POST /api/mobile/chat — one Zenitsu chat turn from the Android app.
 *
 * This is the bearer-authenticated twin of `POST /api/zenitsu/chat`: the same `converse`
 * engine, the same CHAT_TOOLS permission set, the same prompt, the same history and
 * memory read from Postgres, the same usage sink and budget. What differs is only how the
 * caller proves who they are — a Supabase access token instead of a cookie.
 *
 * This route exists so the phone never needs a cookie jar and the web route keeps its
 * single authentication model untouched.
 *
 * Two shapes, one turn. `stream: true` answers with an NDJSON event flow
 * (`delta` / `tool` / `done` / `error`) so the first token reaches the screen while the
 * rest is still being generated; without it the route answers with one JSON object as
 * before. `done` is authoritative in both — whatever was streamed is replaced by it —
 * so a client that only understands the JSON path can ignore the stream entirely.
 * `client_message_id` gives a screen retry the same deduplication the web chat has.
 */

export const runtime = "nodejs";
export const dynamic = "force-dynamic";
export const maxDuration = 60;

const bodySchema = z.object({
  message: z.string().trim().min(1).max(2000),
  conversation_id: z.string().uuid().nullish(),
  /**
   * Opt-in streaming. When true the response is an NDJSON event flow instead of one
   * JSON object; nothing else about the turn changes — same prompt, same tools, same
   * persistence, same rules. The client treats the final event as authoritative.
   */
  stream: z.boolean().optional(),
  /**
   * Client-generated uuid for THIS logical send, reused verbatim when the screen
   * retries a failed request — the server half of "a retry must not duplicate the
   * message". Optional so older callers keep working.
   */
  client_message_id: z.string().uuid().optional(),
});

function failureStatus(failure: string): number {
  if (failure === "no_provider" || failure === "no_eligible_model") return 503;
  if (failure === "budget_exhausted") return 429;
  return 502;
}

export async function POST(request: Request) {
  const requestId = randomUUID();

  // Same cheap check, same wording as the web route: an unconfigured deployment answers in
  // one line before a session is opened or a body is read.
  const anyProvider = ["NVIDIA_API_KEY", "GEMINI_API_KEY", "OPENROUTER_API_KEY"].some((name) =>
    Boolean(process.env[name]?.trim()),
  );
  if (!anyProvider) {
    return json(
      {
        error:
          "Zenitsu is not configured. Add NVIDIA_API_KEY (or GEMINI_API_KEY / OPENROUTER_API_KEY) to the Admin environment and redeploy.",
        request_id: requestId,
      },
      503,
      { "X-Request-ID": requestId },
    );
  }

  // Bearer guard first: 503 unconfigured, 401 no/bad token, 403 non-admin. Only after an
  // administrator is identified does any database work happen, through their own session.
  const context = await requireMobileAdmin(request);
  if ("response" in context) return context.response;
  const headers = { "X-Request-ID": requestId };

  const parsed = await parseMobileBody(request, bodySchema);
  if (!parsed.ok) return parsed.response;
  const { message } = parsed.data;

  let conversationId = parsed.data.conversation_id ?? null;
  if (conversationId && !isUuid(conversationId)) {
    return json({ error: "That conversation id is not valid.", request_id: requestId }, 400, headers);
  }

  // Keyed retry handling — BEFORE any history, memory or model work, so a retry that
  // already reached the server costs nothing. The key is searched across the caller's
  // conversations (RLS-scoped) because the send that most needs deduplication is the
  // first of a new chat whose response — and therefore the new conversation id — was
  // lost in transit.
  const clientMessageId = parsed.data.client_message_id ?? null;
  const wantsStream = parsed.data.stream === true;
  let keyAvailable = true;
  let userAlreadyStored = false;

  if (clientMessageId) {
    const { data: claimedRow, error: claimError } = await context.supabase
      .from("nextvo_zenitsu_messages")
      .select("id, conversation_id, role")
      .eq("client_message_id", clientMessageId)
      .eq("role", "user")
      .limit(1)
      .maybeSingle();

    if (claimError && isMissingKeyColumn(claimError)) {
      keyAvailable = false;
    } else if (claimError) {
      return json({ error: "Could not check this message for a retry.", request_id: requestId }, 500, headers);
    } else if (claimedRow) {
      const claimed = claimedRow as { id: number; conversation_id: string };
      conversationId = claimed.conversation_id;
      const storedReply = await waitStoredReply(context.supabase, conversationId, claimed.id);
      const decision = chatTurnDecision({ id: claimed.id, conversation_id: claimed.conversation_id }, storedReply);
      if (decision.kind === "replay") {
        return replayResponse({
          requestId,
          headers,
          conversationId,
          reply: decision.reply,
          stream: wantsStream,
        });
      }
      userAlreadyStored = true;
    }
  }

  if (!conversationId) {
    const created = await context.supabase
      .from("nextvo_zenitsu_conversations")
      .insert({
        admin_id: context.user.id,
        title: deriveTitle(message),
        last_message_at: new Date().toISOString(),
      })
      .select("id")
      .single();
    if (created.error) {
      return json(
        {
          error: `Zenitsu storage is not ready: ${created.error.message}. Apply supabase/migrations/20261206140000_nextvo_zenitsu_agent.sql.`,
          request_id: requestId,
        },
        503,
        headers,
      );
    }
    conversationId = (created.data as { id: string }).id;
  } else {
    const owned = await context.supabase
      .from("nextvo_zenitsu_conversations")
      .select("id")
      .eq("id", conversationId)
      .eq("admin_id", context.user.id)
      .maybeSingle();
    if (!owned.data) {
      return json({ error: "That conversation does not exist.", request_id: requestId }, 404, headers);
    }
  }

  // History from Postgres, never from the request body: the phone cannot put words into
  // the model's memory of its own prior answers.
  let history: Array<{ role: "user" | "assistant"; content: string }> = [];
  try {
    history = await loadRecentTurns(context.supabase, conversationId);
  } catch {
    // Continue rather than fail: the owner asked a question and should get an answer.
  }

  const memories = await loadMemories(context.supabase);
  const memoryBlock = memoryPromptBlock(memories);
  const settings = await loadZenitsuSettings(context.supabase as never);

  // Claim the key before the model runs: from here the question is stored, so a retry
  // arriving mid-generation finds it and waits for the answer instead of buying a
  // second one. A unique violation means a concurrent attempt already claimed it; any
  // other insert failure falls back to answering now and reporting `stored`.
  if (clientMessageId && keyAvailable && !userAlreadyStored) {
    const { error: claimInsertError } = await context.supabase.from("nextvo_zenitsu_messages").insert({
      conversation_id: conversationId,
      role: "user",
      content: message,
      client_message_id: clientMessageId,
    });
    if (!claimInsertError) {
      userAlreadyStored = true;
    } else if (isUniqueViolation(claimInsertError)) {
      userAlreadyStored = true;
      const { data: raced } = await context.supabase
        .from("nextvo_zenitsu_messages")
        .select("id")
        .eq("conversation_id", conversationId)
        .eq("client_message_id", clientMessageId)
        .eq("role", "user")
        .limit(1)
        .maybeSingle();
      const racedId = (raced as { id: number } | null)?.id;
      if (racedId !== undefined) {
        const racedReply = await waitStoredReply(context.supabase, conversationId, racedId);
        if (racedReply) {
          return replayResponse({ requestId, headers, conversationId, reply: racedReply, stream: wantsStream });
        }
      }
    }
  }

  // Streaming branch: the same turn, delivered as it happens. Everything above this
  // line (auth, ownership, claim, history, memories, settings) is shared with the JSON
  // path below, and everything below the stream (persistence, failure wording) is
  // shared through `persistExchange`.
  if (wantsStream) {
    const stream = buildTurnStream({
      requestId,
      supabase: context.supabase,
      conversationId,
      message,
      history,
      memoryBlock,
      settings,
      userStored: userAlreadyStored,
      clientMessageId: keyAvailable ? clientMessageId : null,
    });
    return new Response(stream, {
      headers: {
        ...headers,
        ...NO_STORE,
        "Content-Type": "application/x-ndjson; charset=utf-8",
        // A proxy must not buffer the stream; the whole point is the first token.
        "X-Accel-Buffering": "no",
      },
    });
  }

  const result = await converse({
    supabase: context.supabase,
    message,
    history,
    memoryBlock,
    settings,
    now: () => new Date(),
    gateway: { sink: supabaseSink(context.supabase as never) },
  });

  // Persist both sides (the question unless the keyed claim already stored it). A
  // failed write must not discard the answer the owner just waited for: the reply is
  // returned either way and the failure is reported alongside it.
  const stored = await persistExchange(context.supabase, conversationId, message, result, {
    userStored: userAlreadyStored,
    clientMessageId: keyAvailable ? clientMessageId : null,
  });

  if (!result.ok) {
    console.warn(`[mobile/chat ${requestId}] turn failed: ${result.failure}`);
    return json(
      {
        error: result.message,
        failure: result.failure,
        conversation_id: conversationId,
        stored,
        request_id: requestId,
      },
      failureStatus(result.failure),
      headers,
    );
  }

  return json(
    {
      reply: result.reply,
      conversation_id: conversationId,
      provider: result.provider,
      model: result.model,
      stored,
      tool_results: result.toolResults.map((tool) => ({
        tool: tool.tool,
        data_available: tool.data_available,
        note: tool.note,
        read_at: tool.read_at,
      })),
      request_id: requestId,
    },
    200,
    headers,
  );
}

// ---------------------------------------------------------------------------------------
// The two response shapes and the persistence they share
// ---------------------------------------------------------------------------------------

type ServerSupabase = Extract<MobileContext, { supabase: unknown }>["supabase"];

/**
 * Waits for the first attempt's answer to land after its question was found stored.
 *
 * A retry that arrives while the original request is still generating must replay that
 * answer rather than pay for a second one, so this polls briefly. It returns null when
 * the original died (nothing stored) or stored a failed reply (no provider — never
 * replayed as an answer); the caller then answers without re-inserting the question.
 * `chatTurnDecision` owns that rule; this function only fetches.
 */
async function waitStoredReply(
  supabase: ServerSupabase,
  conversationId: string,
  afterMessageId: number,
  attempts = 6,
  delayMs = 750,
): Promise<StoredChatReply | null> {
  for (let attempt = 0; attempt < attempts; attempt += 1) {
    const { data } = await supabase
      .from("nextvo_zenitsu_messages")
      .select("content, provider, model")
      .eq("conversation_id", conversationId)
      .eq("role", "assistant")
      .gt("id", afterMessageId)
      .order("id", { ascending: true })
      .limit(1)
      .maybeSingle();
    if (data) {
      const row = data as StoredChatReply;
      return row.provider ? row : null;
    }
    if (attempt < attempts - 1) await new Promise((resolve) => setTimeout(resolve, delayMs));
  }
  return null;
}

/**
 * The replay response: the stored answer, in whichever shape the request asked for.
 *
 * The NDJSON form emits a single `done` event — `done` is authoritative on the client
 * (whatever was streamed is replaced by it), so one event is a complete answer and no
 * deltas are needed. `replayed: true` marks both shapes so nothing can mistake a stored
 * answer for a fresh model call.
 */
function replayResponse(args: {
  requestId: string;
  headers: Record<string, string>;
  conversationId: string;
  reply: StoredChatReply;
  stream: boolean;
}): Response {
  const payload = {
    reply: args.reply.content,
    conversation_id: args.conversationId,
    provider: args.reply.provider,
    model: args.reply.model,
    stored: true,
    tool_results: [],
    replayed: true,
    request_id: args.requestId,
  };

  if (!args.stream) return json(payload, 200, args.headers);

  const encoder = new TextEncoder();
  const stream = new ReadableStream<Uint8Array>({
    start(controller) {
      const event = { type: "done", ...payload };
      controller.enqueue(encoder.encode(`${JSON.stringify(event)}\n`));
      controller.close();
    },
  });
  return new Response(stream, {
    headers: {
      ...args.headers,
      ...NO_STORE,
      "Content-Type": "application/x-ndjson; charset=utf-8",
      "X-Accel-Buffering": "no",
    },
  });
}

/**
 * Writes the exchange to the transcript: always the owner's message, the reply only when
 * there is one. Used by both response shapes so a streamed turn and a JSON turn land in
 * history in exactly the same way — a second copy of this logic is how the two paths
 * would quietly diverge.
 *
 * Returns false when the write failed. The answer is never discarded over a storage
 * failure: the caller reports `stored: false` and the owner still gets the reply.
 */
async function persistExchange(
  supabase: ServerSupabase,
  conversationId: string,
  message: string,
  result: Awaited<ReturnType<typeof converse>>,
  options?: { userStored?: boolean; clientMessageId?: string | null },
): Promise<boolean> {
  const storedTurns: Array<{ role: "user" | "assistant"; content: string; provider?: string; model?: string }> = [];
  if (!options?.userStored) storedTurns.push({ role: "user", content: message });
  if (result.ok) {
    storedTurns.push({ role: "assistant", content: result.reply, provider: result.provider, model: result.model });
  }

  let insert: { error: { message: string } | null } | null = null;
  if (storedTurns.length > 0) {
    insert = await supabase.from("nextvo_zenitsu_messages").insert(
      storedTurns.map((turn) => ({
        conversation_id: conversationId,
        role: turn.role,
        content: turn.content,
        provider: turn.provider ?? null,
        model: turn.model ?? null,
        ...(turn.role === "user" && options?.clientMessageId ? { client_message_id: options.clientMessageId } : {}),
      })),
    );
  }

  await supabase
    .from("nextvo_zenitsu_conversations")
    .update({ updated_at: new Date().toISOString() })
    .eq("id", conversationId);

  // No rows to write (the claim stored the question and the turn failed) counts as
  // stored: the question — which is what `stored` has always promised — is on disk.
  return insert ? !insert.error : true;
}

/**
 * Runs one turn and emits it as NDJSON events.
 *
 *   {"type":"delta","text":...}   provisional text of the round being generated
 *   {"type":"tool","tools":[...]} that round was a tool call — drop the provisional text
 *   {"type":"done",...}           authoritative reply; the same object the JSON path returns
 *   {"type":"error",...}          the turn failed; nothing was stored beyond the question
 *
 * Deltas are provisional on purpose: a round that turns out to be a tool call is JSON,
 * not prose, and the client replaces whatever it buffered with `done.reply` anyway — so
 * a retried provider attempt can never appear twice in the transcript it renders.
 */
function buildTurnStream(args: {
  requestId: string;
  supabase: ServerSupabase;
  conversationId: string;
  message: string;
  history: Array<{ role: "user" | "assistant"; content: string }>;
  memoryBlock: string;
  settings: Awaited<ReturnType<typeof loadZenitsuSettings>>;
  /** The keyed claim already stored the question; only the reply lands below. */
  userStored: boolean;
  clientMessageId: string | null;
}): ReadableStream<Uint8Array> {
  const encoder = new TextEncoder();
  let closed = false;

  return new ReadableStream<Uint8Array>({
    start(controller) {
      const emit = (event: unknown) => {
        if (closed) return;
        try {
          controller.enqueue(encoder.encode(`${JSON.stringify(event)}\n`));
        } catch {
          // The client hung up mid-stream; the turn still finishes and persists.
          closed = true;
        }
      };
      const close = () => {
        if (closed) return;
        closed = true;
        try {
          controller.close();
        } catch {
          // Already closed by the consumer.
        }
      };

      void (async () => {
        try {
          const result = await converse({
            supabase: args.supabase,
            message: args.message,
            history: args.history,
            memoryBlock: args.memoryBlock,
            settings: args.settings,
            now: () => new Date(),
            gateway: { sink: supabaseSink(args.supabase as never) },
            onDelta: (text) => emit({ type: "delta", text }),
            onToolRound: (tools) => emit({ type: "tool", tools }),
          });

          const stored = await persistExchange(args.supabase, args.conversationId, args.message, result, {
            userStored: args.userStored,
            clientMessageId: args.clientMessageId,
          });

          if (!result.ok) {
            emit({
              type: "error",
              error: result.message,
              failure: result.failure,
              tool_results: result.toolResults,
              conversation_id: args.conversationId,
              stored,
              request_id: args.requestId,
            });
            return;
          }

          emit({
            type: "done",
            reply: result.reply,
            conversation_id: args.conversationId,
            provider: result.provider,
            model: result.model,
            stored,
            tool_results: result.toolResults.map((tool) => ({
              tool: tool.tool,
              data_available: tool.data_available,
              note: tool.note,
              read_at: tool.read_at,
            })),
            request_id: args.requestId,
          });
        } catch (error) {
          emit({
            type: "error",
            error: error instanceof Error ? error.message : "Something went wrong while answering.",
            conversation_id: args.conversationId,
            request_id: args.requestId,
          });
        } finally {
          close();
        }
      })();
    },
    cancel() {
      closed = true;
    },
  });
}
