import { json, requireMobileAdmin } from "@/lib/server/mobile/auth";

/**
 * POST /api/mobile/calls/test-ring — ring this phone on demand from Settings.
 *
 * The button exists because "incoming calls are on" is a claim the owner cannot verify
 * until a real product event happens, which may be days away. This creates the same
 * `ringing` session the event dispatcher creates, so the phone's poll, the full-screen
 * notification and the answer/decline screen are exercised on the production path
 * rather than on a preview that could drift away from it.
 *
 * Everything that decides whether the ring may happen lives in nextvo_test_ring: the
 * incoming-calls switch, one ring at a time, the daily ceiling and the owner's
 * identity. This route only carries the caller's token to it and translates a refusal
 * into a message the Settings screen can show, because a refused test is information
 * ("incoming calls are off"), not a server fault.
 */

export const runtime = "nodejs";
export const dynamic = "force-dynamic";

export async function POST(request: Request) {
  const context = await requireMobileAdmin(request);
  if ("response" in context) return context.response;

  const { data, error } = await context.supabase.rpc("nextvo_test_ring", {
    p_reason: "Test incoming call",
  });

  if (error) {
    console.error("[mobile/calls/test-ring] failed", { code: error.code, message: error.message });
    const refused = error.message.includes("switched off") || error.message.includes("daily call limit");
    if (refused) return json({ error: error.message }, 409);
    const missing = /does not exist|not find the function/i.test(error.message);
    return json(
      {
        error: missing
          ? "The test call is not set up. Apply supabase/migrations/20261221000000_nextvo_test_ring.sql."
          : "The test call could not be placed.",
      },
      missing ? 500 : 502,
    );
  }

  return json({ callId: data ?? null, ringing: true }, 201);
}
