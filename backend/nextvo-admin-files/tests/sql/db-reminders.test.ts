import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import test, { after, before } from "node:test";
import { ADMIN_CLAIMS, createHarness, type Harness } from "./harness";

/**
 * STEP 17 verification against a real Postgres.
 *
 * The three things added by 20261219000000 are all state-shaped, so the cases that
 * matter are the ones a state machine can get wrong: a reminder claimed twice, a
 * briefing that jumps from SCHEDULED to HANDLED, a client clock that says "in 10
 * minutes" an hour ago, and a signed-in client trying to ring its own phone on demand.
 */

const MIGRATION = "20261219000000_nextvo_mobile_reliability.sql";

let h: Harness;
const ADMIN = "f0000000-0000-4000-8000-000000000011";
const ADMIN_B = "f0000000-0000-4000-8000-000000000012";

const asAdmin = <T>(sql: string, params: unknown[] = []) => h.as<T>("authenticated", ADMIN, sql, params, ADMIN_CLAIMS);
const asAdminB = <T>(sql: string, params: unknown[] = []) =>
  h.as<T>("authenticated", ADMIN_B, sql, params, ADMIN_CLAIMS);
const asService = <T>(sql: string, params: unknown[] = []) => h.as<T>("service_role", null, sql, params);

before(async () => {
  h = await createHarness();
  await h.raw(
    `insert into auth.users (id, email) values ($1,'reliability-a@nextvo.test'), ($2,'reliability-b@nextvo.test')`,
    [ADMIN, ADMIN_B],
  );
  // The suite dispatches several rings inside a second; the minimum-gap rule is a real
  // product behaviour tested elsewhere and would mask the behaviours here.
  await h.raw(
    `update public.nextvo_notification_rules set min_minutes_between = 0, max_per_day = 500, quiet_from_hour = 0, quiet_to_hour = 0`,
  );
  await h.raw(
    `insert into public.nextvo_zenitsu_call_preferences (admin_id, max_calls_per_day) values ($1, 20), ($2, 20)
     on conflict (admin_id) do update set max_calls_per_day = 20`,
    [ADMIN, ADMIN_B],
  );
  await h.raw(
    `insert into public.nextvo_push_devices (admin_id, token, platform)
     values ($1, 'device-token-a-aaaaaaaaaaaaaaaaaaaa', 'android'),
            ($2, 'device-token-b-bbbbbbbbbbbbbbbbbbbb', 'android')`,
    [ADMIN, ADMIN_B],
  );
});

/**
 * Inserts a reminder that is already due.
 *
 * `nextvo_reminder_create` deliberately clamps a past due time to a minute from now (a
 * device clock that is fast must not produce a ring in the past), so a dispatch test that
 * needs something due RIGHT NOW writes the row directly — as the database owner, which is
 * what the dispatcher's own claim path sees in production.
 */
async function clearReminders() {
  await h.raw(
    `update public.nextvo_mobile_reminders
     set status = 'cancelled', last_reason = 'test cleanup', updated_at = now()
     where status in ('scheduled', 'claimed', 'ringing')`,
  );
}

async function insertDueReminder(adminId: string, message: string, secondsAgo = 60): Promise<string> {
  const rows = await h.raw<{ id: string }>(
    `insert into public.nextvo_mobile_reminders (admin_id, due_at, message, status)
     values ($1, now() - make_interval(secs => $2::double precision), $3, 'scheduled')
     returning id`,
    [adminId, secondsAgo, message],
  );
  return rows[0].id;
}

after(async () => {
  await h?.close();
});

/** Ends ANY open or ringing call for either admin, so one-live-call does not leak between tests. */
async function closeAllCalls() {
  await h.raw(
    `update public.nextvo_call_sessions set ended_at = now(),
       status = case when status = 'connecting' then 'failed' else 'ended' end
     where ended_at is null`,
  );
}

// -------------------------------------------------------------------------------------
// Configurable briefing hours and per-owner switches
// -------------------------------------------------------------------------------------

test("briefing hours and switches are per owner, with the shipped defaults", async () => {
  const rows = await asAdmin<{ morning_hour: number; evening_hour: number; briefings_enabled: boolean }>(
    "select morning_hour, evening_hour, briefings_enabled from public.nextvo_zenitsu_call_preferences where admin_id = $1",
    [ADMIN],
  );
  assert.equal(rows[0].morning_hour, 7);
  assert.equal(rows[0].evening_hour, 20);
  assert.equal(rows[0].briefings_enabled, true);

  // One owner changing their hours must not move the other owner's.
  await asAdmin(
    "update public.nextvo_zenitsu_call_preferences set morning_hour = 6, evening_hour = 21 where admin_id = $1",
    [ADMIN],
  );
  const other = await asAdminB<{ morning_hour: number }>(
    "select morning_hour from public.nextvo_zenitsu_call_preferences where admin_id = $1",
    [ADMIN_B],
  );
  assert.equal(other[0].morning_hour, 7, "another admin's morning hour is untouched");
});

test("the briefing dispatcher honours a per-owner disable without touching anyone else", async () => {
  await closeAllCalls();
  await asAdmin(`update public.nextvo_zenitsu_call_preferences set briefings_enabled = false where admin_id = $1`, [
    ADMIN,
  ]);

  const rows = await asService<{ outcome: string; target_admin: string }>(
    "select * from public.nextvo_dispatch_briefing_call('morning', 'Good morning.', 'Morning briefing')",
  );
  const mine = rows.find((row) => row.target_admin === ADMIN);
  const theirs = rows.find((row) => row.target_admin === ADMIN_B);
  assert.equal(mine?.outcome, "suppressed", "the owner who switched briefings off gets no ring");
  assert.equal(theirs?.outcome, "ringing", "the other owner still rings");

  await asAdmin(`update public.nextvo_zenitsu_call_preferences set briefings_enabled = true where admin_id = $1`, [
    ADMIN,
  ]);
  await closeAllCalls();
});

// -------------------------------------------------------------------------------------
// Durable briefing state
// -------------------------------------------------------------------------------------

test("a briefing is recorded once and a retried cron cannot downgrade its state", async () => {
  const today = await asService<{ id: string; status: string }>(
    "select * from public.nextvo_briefing_upsert($1, 'morning', (now() at time zone 'Africa/Lagos')::date, 'Revenue was flat.', 'Morning briefing')",
    [ADMIN],
  );
  assert.equal(today[0].status, "GENERATED");

  await asService("select * from public.nextvo_briefing_mark($1, 'DELIVERY_PENDING', 'gate allowed', null)", [
    today[0].id,
  ]);
  await asService("select * from public.nextvo_briefing_mark($1, 'DELIVERED', null, null)", [today[0].id]);

  // The Vercel retry: same content, same day. It must not move DELIVERED backwards.
  const retried = await asService<{ id: string; status: string }>(
    "select * from public.nextvo_briefing_upsert($1, 'morning', (now() at time zone 'Africa/Lagos')::date, 'Revenue was flat.', 'Morning briefing')",
    [ADMIN],
  );
  assert.equal(retried[0].id, today[0].id, "the same (admin, kind, day) is one row");
  assert.equal(retried[0].status, "DELIVERED", "a retry cannot downgrade a delivered briefing");
});

test("the briefing state machine refuses an impossible transition", async () => {
  const [row] = await asService<{ id: string }>(
    "select * from public.nextvo_briefing_upsert($1, 'evening', (now() at time zone 'Africa/Lagos')::date, 'Closing numbers.', 'Evening briefing')",
    [ADMIN_B],
  );
  await assert.rejects(
    () => asService("select * from public.nextvo_briefing_mark($1, 'HANDLED', null, null)", [row.id]),
    /cannot move from/i,
  );
  // The legal first step works.
  const moved = await asService<{ status: string }>(
    "select * from public.nextvo_briefing_mark($1, 'DELIVERY_PENDING', 'gate allowed', null)",
    [row.id],
  );
  assert.equal(moved[0].status, "DELIVERY_PENDING");
});

test("briefing history is scoped to its owner and exposes the state the app needs", async () => {
  const mine = await asAdmin<{ status: string }>("select * from public.nextvo_briefing_history(20)");
  assert.ok(mine.length > 0);
  const theirs = await asAdminB<{ id: string }>("select * from public.nextvo_briefing_history(20)");
  assert.equal(
    theirs.some((row) => mine.some((mineRow) => (mineRow as unknown as { id: string }).id === row.id)),
    false,
    "one admin cannot read another admin's briefings",
  );
});

test("a customer cannot read briefings", async () => {
  await assert.rejects(
    () => h.as("authenticated", ADMIN, "select * from public.nextvo_briefing_history(20)", [], {}),
    /Administrator/i,
  );
});

// -------------------------------------------------------------------------------------
// Reminders: creation, validation, idempotency
// -------------------------------------------------------------------------------------

test("a reminder is created with a server-validated due time", async () => {
  const dueAt = new Date(Date.now() + 10 * 60_000).toISOString();
  const [row] = await asAdmin<{ id: string; status: string; due_at: string }>(
    "select * from public.nextvo_reminder_create($1, 'Call the supplier about the delay.', 'Supplier call', null)",
    [dueAt],
  );
  assert.equal(row.status, "scheduled");
  assert.ok(new Date(row.due_at).getTime() >= Date.now() + 9 * 60_000);
});

test("a due time in the past is clamped, not honoured", async () => {
  const past = new Date(Date.now() - 3_600_000).toISOString();
  const [row] = await asAdmin<{ due_at: string }>(
    "select * from public.nextvo_reminder_create($1, 'Should not ring in the past.', null, null)",
    [past],
  );
  const delta = new Date(row.due_at).getTime() - Date.now();
  assert.ok(delta > 0, "a past due time is moved forward rather than fired immediately");
  assert.ok(delta <= 5 * 60_000, "and only by about a minute, not to some arbitrary point");
});

test("a reminder more than a week away is refused", async () => {
  const far = new Date(Date.now() + 30 * 24 * 3_600_000).toISOString();
  await assert.rejects(
    () => asAdmin("select * from public.nextvo_reminder_create($1, 'Next year.', null, null)", [far]),
    /seven days/i,
  );
});

test("an empty message is refused", async () => {
  await assert.rejects(
    () =>
      asAdmin("select * from public.nextvo_reminder_create($1, '   ', null, null)", [
        new Date(Date.now() + 60_000).toISOString(),
      ]),
    /message is required/i,
  );
});

test("the same client key returns the existing reminder instead of a second one", async () => {
  const dueAt = new Date(Date.now() + 20 * 60_000).toISOString();
  const key = "client-key-idempotent";
  const first = await asAdmin<{ id: string }>(
    "select * from public.nextvo_reminder_create($1, 'Idempotent reminder.', null, $2)",
    [dueAt, key],
  );
  const second = await asAdmin<{ id: string }>(
    "select * from public.nextvo_reminder_create($1, 'Idempotent reminder.', null, $2)",
    [dueAt, key],
  );
  assert.equal(second[0].id, first[0].id);
  const count = await asAdmin<{ n: number }>(
    "select count(*)::int as n from public.nextvo_mobile_reminders where client_key = $1",
    [key],
  );
  assert.equal(count[0].n, 1, "a retried save created one row, not two");
});

test("one admin's reminder is invisible to another admin", async () => {
  const [mine] = await asAdmin<{ id: string }>(
    "select * from public.nextvo_reminder_create($1, 'Private reminder.', null, null)",
    [new Date(Date.now() + 30 * 60_000).toISOString()],
  );
  const theirs = await asAdminB<{ id: string }>("select * from public.nextvo_reminder_history(50)");
  assert.equal(
    theirs.some((row) => row.id === mine.id),
    false,
  );
});

// -------------------------------------------------------------------------------------
// Cancelling
// -------------------------------------------------------------------------------------

test("the owner cancels their own reminder, and a second cancel is a no-op", async () => {
  const [row] = await asAdmin<{ id: string }>(
    "select * from public.nextvo_reminder_create($1, 'Cancel me.', null, null)",
    [new Date(Date.now() + 40 * 60_000).toISOString()],
  );
  const cancelled = await asAdmin<{ status: string }>("select * from public.nextvo_reminder_cancel($1)", [row.id]);
  assert.equal(cancelled[0].status, "cancelled");

  const again = await asAdmin<{ status: string }>("select * from public.nextvo_reminder_cancel($1)", [row.id]);
  assert.equal(again[0].status, "cancelled", "cancelling twice does not raise");
});

test("another admin cannot cancel a reminder they do not own", async () => {
  const [row] = await asAdmin<{ id: string }>(
    "select * from public.nextvo_reminder_create($1, 'Not yours to cancel.', null, null)",
    [new Date(Date.now() + 50 * 60_000).toISOString()],
  );
  await assert.rejects(() => asAdminB("select * from public.nextvo_reminder_cancel($1)", [row.id]), /does not exist/i);
});

// -------------------------------------------------------------------------------------
// Dispatch: claim exactly once, ring once
// -------------------------------------------------------------------------------------

test("a due reminder becomes exactly one ringing call, and a second dispatch is a no-op", async () => {
  await closeAllCalls();
  await clearReminders();
  await asAdmin(
    "update public.nextvo_zenitsu_call_preferences set event_calls_enabled = true, max_calls_per_day = 20 where admin_id = $1",
    [ADMIN],
  );

  const rowId = await insertDueReminder(ADMIN, "Ring me for the stand-up.");

  const first = await asService<{ outcome: string; call_id: string | null }>(
    "select * from public.nextvo_dispatch_due_reminders(10, null)",
  );
  const mine = first.filter((entry) => entry.call_id !== null);
  assert.equal(mine.length, 1, "exactly one call was created in this pass");
  assert.equal(mine[0].outcome, "ringing");

  const status = await asAdmin<{ status: string; call_id: string | null }>(
    "select status, call_id from public.nextvo_mobile_reminders where id = $1",
    [rowId],
  );
  assert.equal(status[0].status, "ringing");
  assert.ok(status[0].call_id, "the reminder points at the call it produced");

  // A retried dispatcher must not ring again: the row is no longer 'scheduled'.
  const second = await asService<{ outcome: string }>("select * from public.nextvo_dispatch_due_reminders(10, null)");
  assert.equal(
    second.some((entry) => entry.outcome === "ringing"),
    false,
    "the second pass found nothing to claim",
  );

  await closeAllCalls();
});

test("a not-yet-due reminder is not claimed", async () => {
  await closeAllCalls();
  await clearReminders();
  await asAdmin("select * from public.nextvo_reminder_create($1, 'Later today.', null, null)", [
    new Date(Date.now() + 6 * 3_600_000).toISOString(),
  ]);
  const rows = await asService<{ outcome: string }>("select * from public.nextvo_dispatch_due_reminders(10, null)");
  assert.equal(
    rows.some((entry) => entry.outcome === "ringing"),
    false,
  );
  const stillScheduled = await asAdmin<{ n: number }>(
    "select count(*)::int as n from public.nextvo_mobile_reminders where status = 'scheduled' and due_at > now()",
  );
  assert.ok(stillScheduled[0].n > 0);
});

test("dispatch is not even executable by a signed-in client", async () => {
  // Revoked from authenticated rather than guarded inside the body: the refusal happens
  // at grant time, before any plpgsql runs.
  await assert.rejects(
    () => asAdmin("select * from public.nextvo_dispatch_due_reminders(10, null)"),
    /permission denied for function nextvo_dispatch_due_reminders/i,
  );
});

test("a disabled incoming-calls switch fails the reminder with a reason instead of hanging", async () => {
  await closeAllCalls();
  await clearReminders();
  // Written as the database owner: the preferences table's RLS scopes updates to the
  // caller's own row, so ADMIN flipping ADMIN_B's switch would silently update nothing.
  await h.raw(`update public.nextvo_zenitsu_call_preferences set event_calls_enabled = false where admin_id = $1`, [
    ADMIN_B,
  ]);
  const rowId = await insertDueReminder(ADMIN_B, "Should fail cleanly.");

  await asService("select * from public.nextvo_dispatch_due_reminders(10, null)");
  const status = await asAdminB<{ status: string; last_reason: string }>(
    "select status, last_reason from public.nextvo_mobile_reminders where id = $1",
    [rowId],
  );
  assert.equal(status[0].status, "failed");
  assert.equal(status[0].last_reason, "disabled");

  await h.raw(`update public.nextvo_zenitsu_call_preferences set event_calls_enabled = true where admin_id = $1`, [
    ADMIN_B,
  ]);
  await closeAllCalls();
});

test("ending the ring's call completes the reminder", async () => {
  await closeAllCalls();
  await clearReminders();
  const rowId = await insertDueReminder(ADMIN, "Finish me.");
  await asService("select * from public.nextvo_dispatch_due_reminders(10, null)");

  const [reminder] = await asAdmin<{ call_id: string }>(
    "select call_id from public.nextvo_mobile_reminders where id = $1",
    [rowId],
  );
  await asAdmin("select * from public.nextvo_call_end($1, 'owner')", [reminder.call_id]);

  const done = await asAdmin<{ status: string; completed_at: string | null }>(
    "select status, completed_at from public.nextvo_mobile_reminders where id = $1",
    [rowId],
  );
  assert.equal(done[0].status, "completed");
  assert.ok(done[0].completed_at, "the completion time is recorded");
  await closeAllCalls();
});

// -------------------------------------------------------------------------------------
// Grants: a client cannot move reminder state behind the functions' backs
// -------------------------------------------------------------------------------------

test("a signed-in client cannot claim, complete or rewrite a reminder", async () => {
  const [row] = await asAdmin<{ id: string }>(
    "select * from public.nextvo_reminder_create($1, 'Guarded.', null, null)",
    [new Date(Date.now() + 70 * 60_000).toISOString()],
  );
  await assert.rejects(
    () => asAdmin("update public.nextvo_mobile_reminders set status = 'ringing' where id = $1", [row.id]),
    /permission denied/i,
  );
  await assert.rejects(
    () => asAdmin("delete from public.nextvo_mobile_reminders where id = $1", [row.id]),
    /permission denied/i,
  );
  await assert.rejects(
    () =>
      asAdmin(
        `insert into public.nextvo_mobile_reminders (admin_id, due_at, message) values ($1, now() + interval '1 hour', 'forged')`,
        [ADMIN],
      ),
    /permission denied|violates|check/i,
  );
});

test("a signed-in client cannot write briefing state directly", async () => {
  const [row] = await asAdmin<{ id: string }>("select * from public.nextvo_briefing_history(1)");
  await assert.rejects(
    () => asAdmin("update public.nextvo_mobile_briefings set status = 'HANDLED' where id = $1", [row.id]),
    /permission denied/i,
  );
});

// -------------------------------------------------------------------------------------
// Reversibility
// -------------------------------------------------------------------------------------

test("the migration rolls back cleanly and applies again", async () => {
  const upSql = readFileSync(join(process.cwd(), "supabase", "migrations", MIGRATION), "utf8");
  const downSql = readFileSync(
    join(process.cwd(), "supabase", "migrations", "down", `${MIGRATION.replace(/\.sql$/, ".down.sql")}`),
    "utf8",
  );

  const before = await h.raw<{ present: string }>(
    `select to_regclass('public.nextvo_mobile_reminders')::text as present`,
  );
  assert.equal(before[0].present, "nextvo_mobile_reminders", "the table exists before rollback");

  // The reminder sync trigger points at a call-session column; clear dependent rows the
  // way an operator removing the feature would.
  await h.raw("update public.nextvo_mobile_reminders set call_id = null");
  await h.raw("update public.nextvo_mobile_briefings set call_id = null");
  await h.raw("update public.nextvo_call_sessions set transport = 'browser' where transport = 'mobile'");
  await h.raw("update public.nextvo_call_turns set origin = 'typed' where origin = 'device'");
  await h.db.exec(downSql);

  for (const table of ["nextvo_mobile_reminders", "nextvo_mobile_briefings"]) {
    const rows = await h.raw<{ present: string | null }>(`select to_regclass('public.${table}')::text as present`);
    assert.equal(rows[0].present, null, `${table} should be gone`);
  }
  const cols = await h.raw<{ column_name: string }>(
    `select column_name from information_schema.columns
     where table_name = 'nextvo_zenitsu_call_preferences'
       and column_name in ('morning_hour','evening_hour','briefings_enabled','morning_enabled','evening_enabled')`,
  );
  assert.equal(cols.length, 0, "the preference columns should be gone");

  const fns = await h.raw<{ proname: string }>(
    `select proname from pg_proc where proname in (
       'nextvo_reminder_create','nextvo_reminder_cancel','nextvo_dispatch_due_reminders',
       'nextvo_briefing_upsert','nextvo_briefing_mark','nextvo_briefing_history',
       'nextvo_reminder_history','nextvo_sync_reminder_on_call'
     )`,
  );
  assert.equal(fns.length, 0, "the functions should be gone");

  // The replaced briefing dispatcher must be back to its pre-20261219 body, which does
  // not reference the dropped columns — proved by calling it.
  const restored = await asService<{ outcome: string }>(
    "select * from public.nextvo_dispatch_briefing_call('morning', 'Still works.', 'Morning briefing')",
  );
  assert.ok(Array.isArray(restored));

  await h.db.exec(upSql);

  const after = await h.raw<{ present: string }>(
    `select to_regclass('public.nextvo_mobile_reminders')::text as present`,
  );
  assert.equal(after[0].present, "nextvo_mobile_reminders", "the up file applies again after a rollback");
  const colsBack = await h.raw<{ column_name: string }>(
    `select column_name from information_schema.columns
     where table_name = 'nextvo_zenitsu_call_preferences' and column_name = 'morning_hour'`,
  );
  assert.equal(colsBack.length, 1, "the preference column is back");
});
