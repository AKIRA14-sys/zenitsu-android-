/**
 * The briefing schedule, stated once.
 *
 * The cron expressions live in `vercel.json`: morning at 06:00 UTC and evening at
 * 19:00 UTC. Lagos is UTC+1 with no DST, so those are fixed local times. The app's Home
 * screen shows "next scheduled briefing", and that answer must be derived from the same
 * source rather than guessed in Java — a second copy of the schedule would drift the
 * first time the cron changes.
 *
 * Since 20261219 the owner's preferred hours are stored per owner on
 * `nextvo_zenitsu_call_preferences` (`morning_hour`, `evening_hour`) and are passed in
 * through `BriefingRule.hour`. The constants below remain the FALLBACK for an owner who
 * has never set them, and they still document the deployed cron times.
 *
 * This reports the schedule, not a delivery promise. The rules can suppress a run
 * (disabled, quiet hours). A briefing that is switched off is not "next"; it is reported
 * as disabled so the app can say so instead of showing a time that will not ring.
 */

export type BriefingKind = "morning" | "evening";

/** Default Lagos hours, matching vercel.json's UTC crons (UTC+1, no DST). */
export const BRIEFING_HOURS_LAGOS: Record<BriefingKind, number> = { morning: 7, evening: 20 };

/** The rule kinds that govern each briefing in `nextvo_notification_rules`. */
export const BRIEFING_RULE_KIND: Record<BriefingKind, string> = {
  morning: "morning_briefing",
  evening: "evening_briefing",
};

/**
 * Next occurrence of one Lagos-local hour, as a UTC Date.
 *
 * Lagos is UTC+1 year round, so the UTC hour is the Lagos hour minus one.
 */
export function nextLagosHour(now: Date, lagosHour: number): Date {
  const utcHour = ((Math.trunc(lagosHour) % 24) + 24 - 1 + 24) % 24;
  const candidate = new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth(), now.getUTCDate(), utcHour, 0, 0, 0));
  if (candidate.getTime() <= now.getTime()) {
    candidate.setUTCDate(candidate.getUTCDate() + 1);
  }
  return candidate;
}

export type BriefingRule = {
  kind: string;
  enabled: boolean;
  /** Lagos-local hour for this briefing. Defaults to the shipped schedule when absent. */
  hour?: number;
};

export type NextBriefing =
  | { enabled: true; kind: BriefingKind; at: string; label: string; disabled: BriefingKind[]; hour: number }
  | { enabled: false; kind: BriefingKind; at: null; label: string; disabled: BriefingKind[]; hour: null };

/**
 * The next briefing that is scheduled and switched on.
 *
 * A disabled rule is excluded from "next" rather than shown and then skipped. When both
 * are on, whichever comes sooner wins.
 */
export function nextBriefing(now: Date, rules: BriefingRule[]): NextBriefing {
  const ruleFor = (kind: BriefingKind) => rules.find((entry) => entry.kind === BRIEFING_RULE_KIND[kind]);

  const enabledFor = (kind: BriefingKind): boolean => {
    const rule = ruleFor(kind);
    // No row means the schema default applies. Both briefing rows are seeded enabled by
    // the notifications migration, so absent means "not configured yet" = enabled.
    return rule ? rule.enabled !== false : true;
  };

  const hourFor = (kind: BriefingKind): number => {
    const hour = ruleFor(kind)?.hour;
    return typeof hour === "number" && Number.isInteger(hour) && hour >= 0 && hour <= 23
      ? hour
      : BRIEFING_HOURS_LAGOS[kind];
  };

  const disabled = (["morning", "evening"] as BriefingKind[]).filter((kind) => !enabledFor(kind));
  const candidates = (["morning", "evening"] as BriefingKind[])
    .filter((kind) => enabledFor(kind))
    .map((kind) => ({ kind, hour: hourFor(kind), at: nextLagosHour(now, hourFor(kind)) }))
    .sort((left, right) => left.at.getTime() - right.at.getTime());

  if (candidates.length === 0) {
    return {
      enabled: false,
      kind: "morning",
      at: null,
      label: "Morning and evening briefings are switched off.",
      disabled,
      hour: null,
    };
  }

  const next = candidates[0];
  const label = `${next.kind === "morning" ? "Morning" : "Evening"} briefing`;
  return { enabled: true, kind: next.kind, at: next.at.toISOString(), label, disabled, hour: next.hour };
}
