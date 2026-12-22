import { json, requireMobileAdmin } from "@/lib/server/mobile/auth";
import { dispatchDueReminders } from "@/lib/server/mobile/reminders";
import { pushRingingCalls } from "@/lib/server/mobile/calls";
import { recoverStaleWork, dispatchPendingEventCalls, sweepMissedCalls } from "@/lib/server/zenitsu/event-calls";

/**
 * POST /api/mobile/reminders/dispatch — let the open app ask the server to look at the
 * reminder queue (and the event outbox, as the calls dispatch route already does).
 *
 * The owner cannot name a reminder, a recipient or a time here: the body is ignored
 * entirely. The caller can only ask the server to drain what is already due sooner than
 * the next pass would. Dispatch itself stays a server-only decision — the database
 * function refuses any connection that is not service-role, and the service client is
 * built only after the bearer token has identified an administrator.
 *
 * This is what makes "call me in 10 minutes" reliable while the app is open: the app
 * schedules a local alarm as a prompt, and on fire (or on reconnect) posts here. The
 * server is the source of truth for whether the reminder is due, whether it already
 * rang, and whether the owner's caps allow another call.
 */

export const runtime = "nodejs";
export const dynamic = "force-dynamic";
export const maxDuration = 60;

export async function POST(request: Request) {
  const context = await requireMobileAdmin(request);
  if ("response" in context) return context.response;

  // The body is deliberately unread: every target is chosen by the database from the
  // caller's own reminders, so there is no field through which one admin could ring
  // another admin's phone.
  void request;

  try {
    await recoverStaleWork();

    const [reminders, dispatched, missed] = await Promise.all([
      dispatchDueReminders(context.supabase as never).catch((error: unknown) => {
        console.warn("[mobile/reminders/dispatch] reminder dispatch failed", {
          message: error instanceof Error ? error.message.slice(0, 200) : "unknown",
        });
        return [];
      }),
      dispatchPendingEventCalls().catch(() => []),
      sweepMissedCalls().catch(() => 0),
    ]);

    const pushed = await pushRingingCalls().catch(() => null);

    return json({
      reminders: reminders.filter((result) => result.outcome === "ringing").length,
      reminderDeferred: reminders.filter((result) => result.outcome === "deferred").length,
      reminderSuppressed: reminders.filter((result) => result.outcome === "suppressed").length,
      dispatched: dispatched.filter((result) => result.outcome === "ringing").length,
      deferred: dispatched.filter((result) => result.outcome === "deferred").length,
      suppressed: dispatched.filter((result) => result.outcome === "suppressed").length,
      missed,
      pushed: pushed?.outcomes.filter((outcome) => outcome.status === "sent").length ?? 0,
      calls: [
        ...reminders
          .filter((result) => result.callId !== null)
          .map((result) => ({ callId: result.callId, kind: "reminder" as const })),
        ...dispatched
          .filter((result) => result.callId !== null)
          .map((result) => ({ callId: result.callId, kind: "event" as const, productName: result.productName })),
      ],
    });
  } catch (error) {
    console.error("[mobile/reminders/dispatch] failed", { message: (error as Error).message.slice(0, 200) });
    return json({ error: "Reminder dispatch could not run." }, 500);
  }
}
