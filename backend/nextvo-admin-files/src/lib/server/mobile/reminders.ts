import type { SupabaseClient } from "@supabase/supabase-js";
import { getSupabaseAdminClient } from "@/lib/supabase/admin";

/**
 * Server-side reminders: "call me in 10 minutes", "ring me at 9pm".
 *
 * The owner says the sentence to Zenitsu (chat or call); the tool layer stores a row in
 * `nextvo_mobile_reminders` through `nextvo_reminder_create`. This file is the door the
 * dispatcher uses to turn due rows into ringing calls, plus the small pieces of time
 * arithmetic the tool needs.
 *
 * Two properties this exists for:
 *
 * 1. **Durable.** The reminder outlives the conversation, the process and the app. A
 *    phone that was offline at 21:00 still has the row when it reconnects, and the
 *    dispatcher rings it then (or records why it could not).
 * 2. **Exactly once.** The claim happens in SQL (`for update skip locked` plus a
 *    status-checked update), so two concurrent dispatchers cannot both ring. This file
 *    never decides "is it due" on its own — it asks the database.
 *
 * Tokens and secrets never appear in a result here: every value returned is an id, a
 * status word or a count.
 */

/** How many due reminders one dispatch pass considers. Bounded so a backlog drains steadily. */
export const REMINDER_BATCH = 10;

export type ReminderOutcome = "ringing" | "suppressed" | "deferred" | "ignored" | "failed";

export type ReminderDispatchResult = {
  reminderId: string;
  outcome: ReminderOutcome;
  callId: string | null;
  detail: string | null;
};

type DispatchRow = {
  outcome?: string;
  reminder_id?: string | null;
  call_id?: string | null;
  detail?: string | null;
};

/**
 * Claims due reminders and turns them into ringing calls.
 *
 * Service-role only, enforced in SQL as well as here: the database function refuses any
 * connection that is not `service_role`, so a signed-in client cannot make Zenitsu ring
 * anybody even if this module were reachable from a route that forgot its guard.
 */
export async function dispatchDueReminders(
  supabase?: SupabaseClient | null,
  options: { batch?: number; now?: Date } = {},
): Promise<ReminderDispatchResult[]> {
  const client = supabase === undefined ? getSupabaseAdminClient() : supabase;
  if (!client) throw new Error("Supabase is not configured, so reminders cannot be dispatched.");

  const { data, error } = await client.rpc("nextvo_dispatch_due_reminders", {
    p_batch: options.batch ?? REMINDER_BATCH,
    p_now: (options.now ?? new Date()).toISOString(),
  });

  if (error) {
    throw new Error(`Due reminders could not be dispatched: ${error.message}`);
  }

  const rows = (Array.isArray(data) ? data : data ? [data] : []) as DispatchRow[];
  return rows.map((row) => ({
    reminderId: String(row.reminder_id ?? ""),
    outcome: (row.outcome ?? "ignored") as ReminderOutcome,
    callId: row.call_id ?? null,
    detail: row.detail ?? null,
  }));
}

/**
 * How long until a reminder is due, as a clamped FCM TTL in seconds.
 *
 * A push that arrives after the reminder is pointless, so the TTL is the remaining time
 * (clamped to the same 5..60s window a ring push uses — long enough to survive a short
 * queue delay, short enough not to wake a phone an hour late for a call that has already
 * been missed).
 */
export function reminderPushTtlSeconds(dueAt: string | null, nowMs: number = Date.now()): number {
  if (!dueAt) return 60;
  const remaining = Math.ceil((new Date(dueAt).getTime() - nowMs) / 1000);
  return Math.min(60, Math.max(5, remaining));
}

/** "in 10 minutes" / "at 9pm" → an absolute UTC instant. Null when the phrase is not a time. */
export function parseReminderPhrase(
  text: string,
  now: Date = new Date(),
  timeZone: string = "Africa/Lagos",
): { dueAt: Date; label: string } | null {
  const lower = text.toLowerCase();

  // "in N minutes/hours"
  const inMatch = lower.match(/\bin\s+(\d{1,3})\s*(minute|min|hour|hr)s?\b/);
  if (inMatch) {
    const amount = Number(inMatch[1]);
    if (!Number.isFinite(amount) || amount <= 0) return null;
    const unit = inMatch[2].startsWith("h") ? 3_600_000 : 60_000;
    const dueAt = new Date(now.getTime() + amount * unit);
    const label = inMatch[2].startsWith("h")
      ? `in ${amount} hour${amount === 1 ? "" : "s"}`
      : `in ${amount} minute${amount === 1 ? "" : "s"}`;
    return { dueAt, label };
  }

  // "at H(:MM)? (am|pm)?" — interpreted in Lagos time, the owner's timezone.
  const atMatch = lower.match(/\bat\s+(\d{1,2})(?::(\d{2}))?\s*(am|pm)?\b/);
  if (atMatch) {
    let hour = Number(atMatch[1]);
    const minute = atMatch[2] ? Number(atMatch[2]) : 0;
    const meridiem = atMatch[3];
    if (!Number.isFinite(hour) || !Number.isFinite(minute)) return null;
    if (meridiem === "pm" && hour < 12) hour += 12;
    if (meridiem === "am" && hour === 12) hour = 0;
    if (hour > 23 || minute > 59) return null;

    const dueAt = lagosLocalToUtc(now, hour, minute, timeZone);
    return { dueAt, label: `at ${String(hour).padStart(2, "0")}:${String(minute).padStart(2, "0")}` };
  }

  return null;
}

/**
 * Converts a Lagos-local wall clock on the same day as `now` (or the next day if that
 * time has already passed) into a UTC Date.
 *
 * Lagos is UTC+1 with no DST, so the offset is a constant; using the timezone APIs keeps
 * the intent obvious and survives a future change to the rule.
 */
function lagosLocalToUtc(now: Date, hour: number, minute: number, timeZone: string): Date {
  const formatter = new Intl.DateTimeFormat("en-CA", {
    timeZone,
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hour12: false,
  });
  const parts = formatter.formatToParts(now);
  const get = (type: string) => Number(parts.find((part) => part.type === type)?.value ?? "0");

  // Build today's target in the owner's timezone, then shift by the zone's offset.
  const asUtc = Date.UTC(get("year"), get("month") - 1, get("day"), hour, minute, 0);
  const offsetMinutes = zoneOffsetMinutes(now, timeZone);
  let candidate = new Date(asUtc - offsetMinutes * 60_000);
  if (candidate.getTime() <= now.getTime()) {
    candidate = new Date(candidate.getTime() + 24 * 3_600_000);
  }
  return candidate;
}

/** The zone's offset from UTC, in minutes, at the given instant. */
function zoneOffsetMinutes(at: Date, timeZone: string): number {
  const formatter = new Intl.DateTimeFormat("en-US", {
    timeZone,
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hour12: false,
  });
  const parts = formatter.formatToParts(at);
  const get = (type: string) => Number(parts.find((part) => part.type === type)?.value ?? "0");
  const asUtc = Date.UTC(get("year"), get("month") - 1, get("day"), get("hour"), get("minute"), get("second"));
  return Math.round((asUtc - at.getTime()) / 60_000);
}
