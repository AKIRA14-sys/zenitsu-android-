import { json, requireMobileAdmin } from "@/lib/server/mobile/auth";
import { pushRingingCalls } from "@/lib/server/mobile/calls";
import { dispatchDueReminders } from "@/lib/server/mobile/reminders";
import { recoverUndeliveredBriefings } from "@/lib/server/mobile/briefings";
import { dispatchPendingEventCalls, recoverStaleWork, sweepMissedCalls } from "@/lib/server/zenitsu/event-calls";

/**
 * POST /api/mobile/calls/dispatch — let the open app ask the server to look at the queue.
 *
 * Exactly the web route's semantics, with bearer auth: the caller cannot name an event, a
 * recipient or a reason — it can only ask the server to drain the event outbox sooner than
 * the daily cron would. Dispatch itself stays a server-only decision (the database dispatch
 * function refuses any connection that is not service-role, and the service client is built
 * only after the bearer token has identified an administrator). Recovery runs first, as on the web.
 */

export const runtime = "nodejs";
export const dynamic = "force-dynamic";
export const maxDuration = 60;

export async function POST(request: Request) {
  const context = await requireMobileAdmin(request);
  if ("response" in context) return context.response;

  try {
    await recoverStaleWork();

    // Briefing recovery runs first: a briefing generated while the phone was offline is
    // expired here (rather than left in DELIVERY_PENDING forever) and surfaces in the
    // app as "missed, recovering". Non-fatal, as every recovery pass is.
    const recoveredBriefings = await recoverUndeliveredBriefings().catch(() => 0);

    const [reminders, dispatched, missed] = await Promise.all([
      dispatchDueReminders().catch((error: unknown) => {
        console.warn("[mobile/calls/dispatch] reminder dispatch failed", {
          message: error instanceof Error ? error.message.slice(0, 200) : "unknown",
        });
        return [];
      }),
      dispatchPendingEventCalls(),
      sweepMissedCalls(),
    ]);

    const pushed = await pushRingingCalls().catch(() => null);
    return json({
      dispatched: dispatched.filter((result) => result.outcome === "ringing").length,
      deferred: dispatched.filter((result) => result.outcome === "deferred").length,
      suppressed: dispatched.filter((result) => result.outcome === "suppressed").length,
      reminders: reminders.filter((result) => result.outcome === "ringing").length,
      reminderDeferred: reminders.filter((result) => result.outcome === "deferred").length,
      recoveredBriefings,
      missed,
      pushed: pushed?.outcomes.filter((outcome) => outcome.status === "sent").length ?? 0,
      results: dispatched
        .filter((result) => result.callId !== null)
        .map((result) => ({ callId: result.callId, productName: result.productName })),
      reminderResults: reminders
        .filter((result) => result.callId !== null)
        .map((result) => ({ callId: result.callId })),
    });
  } catch (error) {
    console.error("[mobile/calls/dispatch] failed", { message: (error as Error).message.slice(0, 200) });
    return json({ error: "Event dispatch could not run." }, 500);
  }
}
