import { z } from "zod";
import { json, requireMobileAdmin } from "@/lib/server/mobile/auth";
import { parseMobileBody } from "@/lib/server/mobile/validation";

/**
 * POST /api/mobile/reminders/[id]/cancel — stop a scheduled reminder from ringing.
 *
 * The transition runs through `nextvo_reminder_cancel`, a definer function scoped to
 * auth.uid(), so a guessed id is a 404 rather than a confirmation that it exists, and a
 * reminder that is already ringing is returned unchanged rather than yanked out from
 * under the call screen (the hang-up button is the right control there).
 */

export const runtime = "nodejs";
export const dynamic = "force-dynamic";

const emptySchema = z.object({}).passthrough();

export async function POST(request: Request, context: { params: Promise<{ id: string }> }) {
  const guard = await requireMobileAdmin(request);
  if ("response" in guard) return guard.response;

  const { id } = await context.params;
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(id)) {
    return json({ error: "That reminder id is not valid." }, 400);
  }

  // Body is ignored; the id comes from the path and ownership from the JWT.
  const parsed = await parseMobileBody(request, emptySchema);
  if (!parsed.ok) return parsed.response;

  const { data, error } = await guard.supabase.rpc("nextvo_reminder_cancel", { p_id: id });

  if (error) {
    console.error("[mobile/reminders/cancel] failed", { code: error.code, message: error.message });
    const missing = /does not exist/i.test(error.message);
    if (missing) return json({ error: "That reminder does not exist." }, 404);
    const forbidden = /Administrator access required/i.test(error.message);
    if (forbidden) return json({ error: "That reminder does not exist." }, 404);
    const missingFn = /not find the function/i.test(error.message);
    return json(
      {
        error: missingFn
          ? "Reminders are not set up. Apply supabase/migrations/20261219000000_nextvo_mobile_reliability.sql."
          : "The reminder could not be cancelled.",
      },
      500,
    );
  }

  const row = (Array.isArray(data) ? data[0] : data) as {
    id: string;
    status: string;
    due_at: string;
    message: string;
    reason: string | null;
    call_id: string | null;
    last_reason: string | null;
    completed_at: string | null;
  } | null;

  if (!row) return json({ error: "That reminder does not exist." }, 404);

  return json({
    reminder: {
      id: row.id,
      status: row.status,
      dueAt: row.due_at,
      message: row.message,
      reason: row.reason ?? null,
      callId: row.call_id ?? null,
      lastReason: row.last_reason ?? null,
      completedAt: row.completed_at ?? null,
    },
  });
}
