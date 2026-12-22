import type { SupabaseClient } from "@supabase/supabase-js";
import { getSupabaseAdminClient } from "@/lib/supabase/admin";

/**
 * The durable briefing lifecycle.
 *
 * The cron already generates a briefing, gates it and rings the phone. What it could not
 * do was remember: if the phone was offline, the ring expired as "missed" and nothing
 * recorded that a briefing existed and was never heard. These helpers write the state
 * machine into `nextvo_mobile_briefings` so "what briefings have I missed" has a table
 * answer.
 *
 * The states, and who moves them:
 *
 *   SCHEDULED        seeded when the day's briefing window opens (recovery pass)
 *   GENERATED        the cron wrote the text (nextvo_briefing_upsert)
 *   DELIVERY_PENDING the gate allowed it and a delivery attempt is about to happen
 *   DELIVERED        WhatsApp accepted it / the phone rung
 *   EXPIRED          the ring went unanswered or there was no device to ring
 *   RECOVERY_PENDING the app reconnected and asked for what it missed
 *   RECOVERED        the briefing text was handed to the app
 *   HANDLED          the owner has seen it
 *
 * Every transition runs through `nextvo_briefing_mark`, which validates it in SQL, so an
 * impossible jump is refused rather than stored. All of these are service-role only.
 */

/** The Lagos day a briefing belongs to, as a YYYY-MM-DD string. */
export function lagosDate(now: Date = new Date()): string {
  // en-CA yields ISO-style YYYY-MM-DD for the given timezone.
  return new Intl.DateTimeFormat("en-CA", {
    timeZone: "Africa/Lagos",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  }).format(now);
}

export type BriefingStateResult = { ok: boolean; id?: string; error?: string };

/**
 * Records that a briefing was generated for each owner with a registered device.
 *
 * One row per (admin, kind, day); a retried cron conflicts on the unique key and the
 * existing row keeps its state, so a Vercel retry cannot downgrade DELIVERED back to
 * GENERATED.
 */
export async function recordGeneratedBriefing(options: {
  kind: "morning" | "evening";
  message: string;
  reason: string;
  now?: Date;
  supabase?: SupabaseClient | null;
}): Promise<{ recorded: number; error?: string }> {
  const client = options.supabase === undefined ? getSupabaseAdminClient() : options.supabase;
  if (!client) return { recorded: 0, error: "supabase_unconfigured" };

  const forDate = lagosDate(options.now ?? new Date());

  // Only owners who can actually receive the phone surface need a row: an owner with no
  // registered device gets the briefing through WhatsApp as before, and a row claiming
  // DELIVERY_PENDING would be a lie.
  const { data: devices, error: deviceError } = await client
    .from("nextvo_push_devices")
    .select("admin_id")
    .eq("active", true);

  if (deviceError) return { recorded: 0, error: deviceError.message };

  const adminIds = Array.from(new Set(((devices ?? []) as Array<{ admin_id: string }>).map((row) => row.admin_id)));
  if (adminIds.length === 0) return { recorded: 0 };

  let recorded = 0;
  for (const adminId of adminIds) {
    const { error } = await client.rpc("nextvo_briefing_upsert", {
      p_admin_id: adminId,
      p_kind: options.kind,
      p_for_date: forDate,
      p_message: options.message,
      p_reason: options.reason,
    });
    if (error) {
      console.error("[mobile/briefings] upsert failed", { message: error.message.slice(0, 200) });
      return { recorded, error: error.message };
    }
    recorded += 1;
  }

  return { recorded };
}

/** Moves every row for this (kind, day) into `to`, skipping ones already past it. */
export async function markBriefingsForDay(options: {
  kind: "morning" | "evening";
  to: "GENERATED" | "DELIVERY_PENDING" | "DELIVERED" | "EXPIRED" | "RECOVERY_PENDING" | "RECOVERED" | "HANDLED";
  reason?: string;
  now?: Date;
  supabase?: SupabaseClient | null;
}): Promise<number> {
  const client = options.supabase === undefined ? getSupabaseAdminClient() : options.supabase;
  if (!client) return 0;

  const forDate = lagosDate(options.now ?? new Date());

  const { data, error } = await client
    .from("nextvo_mobile_briefings")
    .select("id, status")
    .eq("kind", options.kind)
    .eq("for_date", forDate);

  if (error || !data) return 0;

  let moved = 0;
  for (const row of data as Array<{ id: string; status: string }>) {
    if (row.status === options.to) continue;
    const { error: markError } = await client.rpc("nextvo_briefing_mark", {
      p_id: row.id,
      p_status: options.to,
      p_reason: options.reason ?? null,
      p_call_id: null,
    });
    // A refused transition is not an error worth failing the cron over: it means the row
    // is already further along, which is the desired outcome anyway.
    if (!markError) moved += 1;
  }
  return moved;
}

/**
 * Reconciles briefings that were generated but never delivered — the offline-recovery
 * path. Called when the app reconnects (foreground, network, or a dispatch pass).
 *
 * A briefing in GENERATED or DELIVERY_PENDING whose ring is gone becomes EXPIRED, which
 * is what the app then surfaces as "missed". The briefing text is still there, so the
 * owner reads it instead of losing it.
 */
export async function recoverUndeliveredBriefings(
  supabase?: SupabaseClient | null,
  now: Date = new Date(),
): Promise<number> {
  const client = supabase === undefined ? getSupabaseAdminClient() : supabase;
  if (!client) return 0;

  const cutoff = new Date(now.getTime() - 15 * 60_000).toISOString();

  const { data, error } = await client
    .from("nextvo_mobile_briefings")
    .select("id, status, updated_at")
    .in("status", ["GENERATED", "DELIVERY_PENDING"])
    .lt("updated_at", cutoff)
    .limit(50);

  if (error || !data) return 0;

  let recovered = 0;
  for (const row of data as Array<{ id: string }>) {
    const { error: markError } = await client.rpc("nextvo_briefing_mark", {
      p_id: row.id,
      p_status: "EXPIRED",
      p_reason: "not delivered within 15 minutes",
      p_call_id: null,
    });
    if (!markError) recovered += 1;
  }
  return recovered;
}
