import { z } from "zod";
import { json, requireMobileAdmin } from "@/lib/server/mobile/auth";
import { parseMobileBody } from "@/lib/server/mobile/validation";

/**
 * GET /api/mobile/reminders — the reminders list the app shows, and POST to raise one.
 *
 * Scoping is the database's job: `nextvo_reminder_history` filters on auth.uid() and
 * re-checks admin rights inside Postgres, so a bug here cannot widen what comes back.
 *
 * POST is the app's own "set a reminder" path (the quick action on the Calls screen and
 * the typed fallback during a call). It does NOT parse natural language — the assistant
 * does that through its tool — it takes an explicit due time so the UI can show exactly
 * what will happen. The due time is validated against the server clock in
 * `nextvo_reminder_create`, not trusted from the device.
 */

export const runtime = "nodejs";
export const dynamic = "force-dynamic";

type ReminderRow = {
  id: string;
  due_at: string;
  requested_at: string;
  message: string;
  reason: string | null;
  status: string;
  call_id: string | null;
  last_reason: string | null;
  created_at: string;
  updated_at: string;
  completed_at: string | null;
};

function view(row: ReminderRow) {
  return {
    id: row.id,
    dueAt: row.due_at,
    requestedAt: row.requested_at,
    message: row.message,
    reason: row.reason ?? null,
    status: row.status,
    callId: row.call_id ?? null,
    lastReason: row.last_reason ?? null,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
    completedAt: row.completed_at ?? null,
  };
}

export async function GET(request: Request) {
  const context = await requireMobileAdmin(request);
  if ("response" in context) return context.response;

  const params = new URL(request.url).searchParams;
  const limit = Number(params.get("limit") ?? 20);
  const includeCompleted = params.get("includeCompleted") !== "false";

  const { data, error } = await context.supabase.rpc("nextvo_reminder_history", {
    p_limit: Number.isFinite(limit) ? limit : 20,
    p_include_completed: includeCompleted,
  });

  if (error) {
    console.error("[mobile/reminders] list failed", { code: error.code, message: error.message });
    const missing = /does not exist|not find the function/i.test(error.message);
    return json(
      {
        error: missing
          ? "Reminders are not set up. Apply supabase/migrations/20261219000000_nextvo_mobile_reliability.sql."
          : "Reminders could not be loaded.",
      },
      500,
    );
  }

  return json({ reminders: ((data ?? []) as ReminderRow[]).map(view) });
}

const createSchema = z
  .object({
    dueAt: z.string().datetime({ offset: true }),
    message: z.string().trim().min(1).max(8000),
    reason: z.string().trim().max(200).optional(),
    clientKey: z.string().trim().min(1).max(120).optional(),
  })
  .refine((value) => Object.values(value).some((entry) => entry !== undefined), {
    message: "Send at least one field.",
  });

/** POST — raise a reminder for this owner. The due time is re-validated server-side. */
export async function POST(request: Request) {
  const context = await requireMobileAdmin(request);
  if ("response" in context) return context.response;

  const parsed = await parseMobileBody(request, createSchema);
  if (!parsed.ok) return parsed.response;

  const { data, error } = await context.supabase.rpc("nextvo_reminder_create", {
    p_due_at: parsed.data.dueAt,
    p_message: parsed.data.message,
    p_reason: parsed.data.reason ?? null,
    p_client_key: parsed.data.clientKey ?? null,
  });

  if (error) {
    console.error("[mobile/reminders] create failed", { code: error.code, message: error.message });
    const invalid = /required|at most|due time/i.test(error.message);
    if (invalid) return json({ error: error.message }, 400);
    const missing = /does not exist|not find the function/i.test(error.message);
    return json(
      {
        error: missing
          ? "Reminders are not set up. Apply supabase/migrations/20261219000000_nextvo_mobile_reliability.sql."
          : "The reminder could not be saved.",
      },
      500,
    );
  }

  const row = (Array.isArray(data) ? data[0] : data) as ReminderRow | null;
  if (!row) return json({ error: "The reminder could not be saved." }, 500);
  return json({ reminder: view(row) }, 201);
}
