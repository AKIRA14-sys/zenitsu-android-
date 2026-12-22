import { z } from "zod";
import { json, requireMobileAdmin } from "@/lib/server/mobile/auth";
import { mobileListQuery } from "@/lib/server/mobile/validation";

/**
 * GET /api/mobile/calls/history — the Call history screen's list.
 *
 * Scoping is the database's job: nextvo_call_history_mobile filters on auth.uid() and
 * re-checks admin rights inside Postgres, so a bug here cannot widen what comes back.
 * The response includes direction (incoming/outgoing), status (including missed,
 * declined and failed), timestamps and the stored summary for each call.
 *
 * `direction` and `status` are pushed into the same function rather than applied to the
 * page it returns: filtering a page is not filtering history, because the page is a
 * window over the most recent rows and a filter that sees only that window cannot say
 * anything about the calls outside it. The database filters first and pages over the
 * matches, so an empty result means "none of those", not "none of those in this page".
 */

const CALL_DIRECTIONS = ["incoming", "outgoing"] as const;
const CALL_STATUSES = ["ringing", "connecting", "active", "ended", "failed", "declined", "missed"] as const;

/**
 * The shared list query plus the two call filters. They are enumerated rather than
 * passed through: an unrecognised value reaching Postgres makes the function return
 * nothing, which is the safe answer but reports a client typo as "no calls", so it is
 * refused here with a 400 instead.
 */
const historyQuery = mobileListQuery.extend({
  direction: z.enum(CALL_DIRECTIONS).optional(),
  status: z.enum(CALL_STATUSES).optional(),
});

export const runtime = "nodejs";
export const dynamic = "force-dynamic";

export async function GET(request: Request) {
  const context = await requireMobileAdmin(request);
  if ("response" in context) return context.response;

  const params = new URL(request.url).searchParams;
  let parsed: ReturnType<typeof historyQuery.parse>;
  try {
    parsed = historyQuery.parse({
      q: params.get("q") ?? undefined,
      limit: params.get("limit") ?? undefined,
      offset: params.get("offset") ?? undefined,
      direction: params.get("direction") ?? undefined,
      status: params.get("status") ?? undefined,
    });
  } catch {
    return json({ error: "That search is not valid." }, 400);
  }

  // Close out calls abandoned by a crashed app so history is accurate and the
  // one-live-call rule does not block the owner from calling again.
  const sweep = await context.supabase.rpc("nextvo_call_sweep_abandoned", { p_grace_minutes: 20 });
  if (sweep.error) console.error("[mobile/calls/history] sweep failed", { code: sweep.error.code });

  const { data, error } = await context.supabase.rpc("nextvo_call_history_mobile", {
    p_query: parsed.q ?? null,
    p_limit: parsed.limit,
    p_offset: parsed.offset,
    p_direction: parsed.direction ?? null,
    p_status: parsed.status ?? null,
  });
  if (error) {
    console.error("[mobile/calls/history] failed", { code: error.code, message: error.message });
    const missing = /does not exist|not find the function/i.test(error.message);
    return json(
      {
        error: missing
          ? "Call history is not set up. Apply supabase/migrations/20261215100000_nextvo_zenitsu_mobile.sql and 20261220000000_nextvo_call_history_filters.sql."
          : "Call history could not be loaded.",
      },
      500,
    );
  }

  const calls = (data ?? []).map((row: Record<string, unknown>) => ({
    id: row.id,
    status: row.status,
    direction: row.direction,
    transport: row.transport,
    startedAt: row.started_at,
    endedAt: row.ended_at,
    endedReason: row.ended_reason,
    ringReason: row.ring_reason,
    note: row.note,
    turnCount: Number(row.turn_count ?? 0),
    openingLine: row.opening_line,
    summary: row.summary ?? null,
    followUps: Array.isArray(row.follow_ups) ? row.follow_ups : [],
  }));

  return json({
    calls,
    hasMore: calls.length === parsed.limit,
    query: parsed.q ?? null,
    direction: parsed.direction ?? null,
    status: parsed.status ?? null,
  });
}
