import type { SupabaseClient } from "@supabase/supabase-js";
import { z } from "zod";
import { json, requireMobileAdmin } from "@/lib/server/mobile/auth";
import { parseMobileBody } from "@/lib/server/mobile/validation";
import { nextBriefing, type BriefingRule } from "@/lib/server/mobile/schedule";

/**
 * GET/PATCH /api/mobile/settings — the Settings screen's server-side half.
 *
 * The settings screen edits things that already exist in the database, and nothing new:
 * the per-owner call preferences (`nextvo_zenitsu_call_preferences`) and the `zenitsu`
 * store settings row (voice id and the address used). There is no new settings table and
 * no parallel copy of these values to drift.
 *
 * - "Incoming calls" and the briefing switches are real gates read by the server: an
 *   incoming call is suppressed when `event_calls_enabled` is false, and a briefing ring
 *   is suppressed when its per-owner switch is off. The response reads them back after a
 *   write so the app shows what is stored, not what it hoped.
 * - Briefing hours (`morningHour` / `eveningHour`) are per owner and drive the "next
 *   briefing" time the Home screen shows. They are stored beside the other call
 *   preferences rather than in a second settings table.
 * - Quiet hours belong to the GLOBAL notification rules (one row per kind for the whole
 *   installation, because WhatsApp delivers to a single operator number). They are
 *   readable here and shown in the app, but they are not writable from a phone: one
 *   owner's quiet window must not silence another owner's alerts. Editing them belongs
 *   to the admin web settings page.
 * - The `zenitsu` store row is merged, never replaced, so saving an address cannot wipe
 *   the owner's instructions, model budget or voice id.
 */

export const runtime = "nodejs";
export const dynamic = "force-dynamic";

const PREFS_COLUMNS =
  "admin_id, event_calls_enabled, ringtone_enabled, max_calls_per_day, ring_seconds, " +
  "morning_hour, evening_hour, briefings_enabled, morning_enabled, evening_enabled";
const RULE_COLUMNS = "kind, label, enabled, quiet_from_hour, quiet_to_hour";

const patchSchema = z
  .object({
    incomingCallsEnabled: z.boolean().optional(),
    briefingsEnabled: z.boolean().optional(),
    morningEnabled: z.boolean().optional(),
    eveningEnabled: z.boolean().optional(),
    morningHour: z.number().int().min(0).max(23).optional(),
    eveningHour: z.number().int().min(0).max(23).optional(),
    ringSeconds: z.number().int().min(15).max(120).optional(),
    addressAs: z.string().trim().min(1).max(40).optional(),
  })
  .refine((value) => Object.values(value).some((entry) => entry !== undefined), {
    message: "Send at least one setting to change.",
  });

type PrefsRow = {
  event_calls_enabled: boolean;
  ringtone_enabled: boolean;
  max_calls_per_day: number;
  ring_seconds: number;
  morning_hour: number;
  evening_hour: number;
  briefings_enabled: boolean;
  morning_enabled: boolean;
  evening_enabled: boolean;
};

type RuleRow = { kind: string; label: string; enabled: boolean; quiet_from_hour: number; quiet_to_hour: number };

const DEFAULT_PREFS: PrefsRow = {
  event_calls_enabled: true,
  ringtone_enabled: true,
  max_calls_per_day: 3,
  ring_seconds: 45,
  morning_hour: 7,
  evening_hour: 20,
  briefings_enabled: true,
  morning_enabled: true,
  evening_enabled: true,
};

async function readSettings(supabase: SupabaseClient, now: Date = new Date()) {
  const [prefsResult, rulesResult] = await Promise.all([
    supabase.from("nextvo_zenitsu_call_preferences").select(PREFS_COLUMNS).maybeSingle(),
    supabase
      .from("nextvo_notification_rules")
      .select(RULE_COLUMNS)
      .in("kind", ["morning_briefing", "evening_briefing"]),
  ]);

  if (prefsResult.error) throw new Error(prefsResult.error.message);
  if (rulesResult.error) throw new Error(rulesResult.error.message);

  const prefs = { ...DEFAULT_PREFS, ...((prefsResult.data as PrefsRow | null) ?? {}) };

  const rules = (rulesResult.data ?? []) as RuleRow[];
  const briefingsRule = (kind: string) => rules.find((rule) => rule.kind === kind);
  const morning = briefingsRule("morning_briefing");
  const evening = briefingsRule("evening_briefing");

  // The phone owner's own switch is what the app edits. The global rule is reported
  // separately and read-only: it gates WhatsApp for the whole installation.
  const briefingRules: BriefingRule[] = [
    {
      kind: "morning_briefing",
      enabled: prefs.briefings_enabled && prefs.morning_enabled && (morning?.enabled ?? true),
      hour: prefs.morning_hour,
    },
    {
      kind: "evening_briefing",
      enabled: prefs.briefings_enabled && prefs.evening_enabled && (evening?.enabled ?? true),
      hour: prefs.evening_hour,
    },
  ];

  // "Briefings on" means both are on; a single rule left enabled is reported as such
  // rather than flattened into a boolean that hides the difference.
  const briefingsEnabled = prefs.briefings_enabled;

  return {
    incomingCallsEnabled: prefs.event_calls_enabled,
    briefingsEnabled,
    morningEnabled: prefs.morning_enabled,
    eveningEnabled: prefs.evening_enabled,
    morningHour: prefs.morning_hour,
    eveningHour: prefs.evening_hour,
    quietHours: {
      from: morning?.quiet_from_hour ?? evening?.quiet_from_hour ?? 22,
      to: morning?.quiet_to_hour ?? evening?.quiet_to_hour ?? 7,
      editable: false,
    },
    ringSeconds: prefs.ring_seconds,
    schedule: nextBriefing(now, briefingRules),
    // The global WhatsApp gate, shown for context. Not editable from the phone.
    delivery: {
      morningBriefingEnabled: morning?.enabled ?? true,
      eveningBriefingEnabled: evening?.enabled ?? true,
      editable: false,
    },
  };
}

/** GET — current settings, the schedule and what each toggle actually controls. */
export async function GET(request: Request) {
  const context = await requireMobileAdmin(request);
  if ("response" in context) return context.response;

  try {
    const settings = await readSettings(context.supabase);
    return json({
      settings,
      notes: {
        quietHours:
          "Quiet hours are Lagos time (UTC+1) and apply to every alert for the whole shop. They are shown here but changed from the admin web settings, so one owner's quiet window cannot silence another.",
        briefings:
          "Your briefing switches control the ring on this phone. The morning and evening times are yours to set; the WhatsApp briefing follows the shop-wide schedule.",
      },
    });
  } catch (error) {
    console.error("[mobile/settings] read failed", { message: error instanceof Error ? error.message : "unknown" });
    return json({ error: "Settings could not be loaded." }, 500);
  }
}

/** PATCH — change one or more settings, then read them back. */
export async function PATCH(request: Request) {
  const context = await requireMobileAdmin(request);
  if ("response" in context) return context.response;

  const parsed = await parseMobileBody(request, patchSchema);
  if (!parsed.ok) return parsed.response;
  const change = parsed.data;

  try {
    const preferenceKeys: Array<keyof typeof change> = [
      "incomingCallsEnabled",
      "ringSeconds",
      "briefingsEnabled",
      "morningEnabled",
      "eveningEnabled",
      "morningHour",
      "eveningHour",
    ];
    const touchesPreferences = preferenceKeys.some((key) => change[key] !== undefined);

    if (touchesPreferences) {
      const update: Record<string, unknown> = { admin_id: context.user.id, updated_at: new Date().toISOString() };
      if (change.incomingCallsEnabled !== undefined) update.event_calls_enabled = change.incomingCallsEnabled;
      if (change.ringSeconds !== undefined) update.ring_seconds = change.ringSeconds;
      if (change.briefingsEnabled !== undefined) update.briefings_enabled = change.briefingsEnabled;
      if (change.morningEnabled !== undefined) update.morning_enabled = change.morningEnabled;
      if (change.eveningEnabled !== undefined) update.evening_enabled = change.eveningEnabled;
      if (change.morningHour !== undefined) update.morning_hour = change.morningHour;
      if (change.eveningHour !== undefined) update.evening_hour = change.eveningHour;
      // Upsert so a first toggle creates this owner's preferences row with the schema
      // defaults for the columns not named, and later toggles update only what was sent.
      const { error } = await context.supabase
        .from("nextvo_zenitsu_call_preferences")
        .upsert(update, { onConflict: "admin_id" });
      if (error) throw new Error(error.message);
    }

    if (change.addressAs !== undefined) {
      // Merge into the existing zenitsu settings row rather than overwriting the rest of
      // the owner's configuration (model budget, voice id, instructions).
      const { data: existing, error: readError } = await context.supabase
        .from("nextvo_store_settings")
        .select("key, value")
        .eq("key", "zenitsu")
        .maybeSingle();
      if (readError) throw new Error(readError.message);
      const current =
        existing &&
        typeof (existing as { value?: unknown }).value === "object" &&
        (existing as { value?: unknown }).value
          ? ({ ...((existing as { value: Record<string, unknown> }).value ?? {}) } as Record<string, unknown>)
          : {};
      current.addressAs = change.addressAs;

      // Read-then-write on a single known key, as the web settings page does.
      const { error } = await context.supabase
        .from("nextvo_store_settings")
        .upsert({ key: "zenitsu", value: current }, { onConflict: "key" });
      if (error) throw new Error(error.message);
    }

    const settings = await readSettings(context.supabase);
    return json({ settings });
  } catch (error) {
    const message = error instanceof Error ? error.message : "unknown";
    console.error("[mobile/settings] write failed", { message });
    const missing = /does not exist|relation/i.test(message);
    return json(
      {
        error: missing
          ? "Settings storage is not set up. Apply the Zenitsu migrations first."
          : "Settings could not be saved.",
      },
      500,
    );
  }
}
