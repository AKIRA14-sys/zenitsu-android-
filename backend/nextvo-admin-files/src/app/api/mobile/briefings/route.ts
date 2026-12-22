import { json, requireMobileAdmin } from "@/lib/server/mobile/auth";

/**
 * GET /api/mobile/briefings — the durable briefing history for this owner.
 *
 * Scoping is the database's job: `nextvo_briefing_history` filters on auth.uid() and
 * re-checks admin rights inside Postgres. The rows carry the explicit state machine
 * (SCHEDULED → GENERATED → DELIVERY_PENDING → DELIVERED / EXPIRED → RECOVERY_PENDING →
 * RECOVERED → HANDLED) so the app can show "missed, recovering" instead of silently
 * dropping a briefing that was generated while the phone was offline.
 *
 * There is deliberately no POST: briefings are written by the cron through service-role
 * functions. A browser that could write a briefing could forge one.
 */

export const runtime = "nodejs";
export const dynamic = "force-dynamic";

type BriefingRow = {
  id: string;
  kind: string;
  for_date: string;
  status: string;
  message: string | null;
  reason: string | null;
  call_id: string | null;
  created_at: string;
  updated_at: string;
  delivered_at: string | null;
  handled_at: string | null;
};

export async function GET(request: Request) {
  const context = await requireMobileAdmin(request);
  if ("response" in context) return context.response;

  const params = new URL(request.url).searchParams;
  const limit = Number(params.get("limit") ?? 20);

  const { data, error } = await context.supabase.rpc("nextvo_briefing_history", {
    p_limit: Number.isFinite(limit) ? limit : 20,
  });

  if (error) {
    console.error("[mobile/briefings] list failed", { code: error.code, message: error.message });
    const missing = /does not exist|not find the function/i.test(error.message);
    return json(
      {
        error: missing
          ? "Briefings are not set up. Apply supabase/migrations/20261219000000_nextvo_mobile_reliability.sql."
          : "Briefings could not be loaded.",
      },
      500,
    );
  }

  const briefings = ((data ?? []) as BriefingRow[]).map((row) => ({
    id: row.id,
    kind: row.kind,
    forDate: row.for_date,
    status: row.status,
    message: row.message ?? null,
    reason: row.reason ?? null,
    callId: row.call_id ?? null,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
    deliveredAt: row.delivered_at ?? null,
    handledAt: row.handled_at ?? null,
    // Convenience for the app: a briefing the owner has not seen yet.
    needsAttention: ["EXPIRED", "RECOVERY_PENDING", "DELIVERY_PENDING"].includes(row.status),
  }));

  return json({ briefings });
}
