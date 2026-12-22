-- =====================================================================================
-- STEP 17 — Durable briefing state, server-side reminders, and mobile settings times
--
-- Three reliability gaps in the mobile channel, all of the same shape: state that only
-- existed while a process was running.
--
--   1. BRIEFING LIFECYCLE. The briefing cron generated text, sent WhatsApp, rang phones
--      and then forgot. If the owner was offline, the ring expired as "missed" with no
--      record that a briefing existed and was never heard. `nextvo_mobile_briefings`
--      makes the briefing a durable row with an explicit state machine:
--        SCHEDULED -> GENERATED -> DELIVERY_PENDING -> DELIVERED | EXPIRED
--                                  EXPIRED -> RECOVERY_PENDING -> RECOVERED -> HANDLED
--      The state is written by the server (definer functions) and read by the app, so
--      "what briefings have I missed" has a table answer rather than a log scrape.
--
--   2. SERVER-SIDE REMINDERS. The owner can say "call me in 10 minutes" or "ring me at
--      9pm". Today nothing stores that request, so it dies with the conversation.
--      `nextvo_mobile_reminders` stores it durably; `nextvo_dispatch_due_reminders`
--      turns due rows into ringing calls using the SAME preferences, caps and one-ring
--      rule as event and briefing calls. Idempotent: a reminder is claimed exactly once,
--      so a retried dispatcher cannot ring twice.
--
--   3. CONFIGURABLE BRIEFING HOURS. The cron times are fixed in vercel.json, but the
--      owner-visible schedule (what Home shows, what the settings screen edits) lived in
--      a hard-coded constant. The hours are added to the existing per-owner preferences
--      row so the schedule is stored beside the other call preferences, not in a second
--      settings table.
--
-- Reuse, stated so it cannot be forgotten: this migration creates NO second preferences
-- store, NO second settings table and NO parallel call pipeline. Briefings and reminders
-- both reuse `nextvo_call_sessions`, `nextvo_zenitsu_call_preferences` and
-- `nextvo_notification_rules`. The reminder table exists because no table in the schema
-- can represent "ring me at a future time" — `nextvo_zenitsu_events` is keyed to product
-- publications, and `nextvo_call_sessions.ring_expires_at` is capped at 120 seconds.
--
-- Nothing here is destructive: additive tables, additive columns, additive functions.
--
-- Apply order: after 20261215100000_nextvo_zenitsu_mobile.sql.
-- Filename:    20261219000000_nextvo_mobile_reliability.sql
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. Configurable briefing hours (per owner, on the existing preferences row)
--
-- The cron still fires at fixed UTC times; these hours are what the app displays and
-- what the settings screen edits. They are stored per owner because two owners in
-- different routines legitimately want different "morning". Lagos is UTC+1 with no DST,
-- so an hour is an hour.
-- -------------------------------------------------------------------------------------
alter table public.nextvo_zenitsu_call_preferences
  add column if not exists morning_hour integer not null default 7
    check (morning_hour between 0 and 23);
alter table public.nextvo_zenitsu_call_preferences
  add column if not exists evening_hour integer not null default 20
    check (evening_hour between 0 and 23);

-- Per-owner briefing switches. The existing `nextvo_notification_rules` rows are GLOBAL
-- (one row for the whole installation, because WhatsApp delivers to one operator
-- number), so writing a phone owner's toggle into them changed every other admin's
-- briefing too. These three columns are the phone owner's own switch; the global rules
-- stay the WhatsApp-level gate and are shown read-only in the app.
alter table public.nextvo_zenitsu_call_preferences
  add column if not exists briefings_enabled boolean not null default true;
alter table public.nextvo_zenitsu_call_preferences
  add column if not exists morning_enabled boolean not null default true;
alter table public.nextvo_zenitsu_call_preferences
  add column if not exists evening_enabled boolean not null default true;

comment on column public.nextvo_zenitsu_call_preferences.morning_hour is
  'Lagos-local hour the morning briefing is scheduled for (0-23). Display and settings only; the cron fires at a fixed UTC time and this hour chooses which briefing label and next-time the app shows.';
comment on column public.nextvo_zenitsu_call_preferences.evening_hour is
  'Lagos-local hour the evening briefing is scheduled for (0-23). Same contract as morning_hour.';
comment on column public.nextvo_zenitsu_call_preferences.briefings_enabled is
  'Master switch for this owner''s briefing phone rings. Per owner, unlike nextvo_notification_rules which is global.';
comment on column public.nextvo_zenitsu_call_preferences.morning_enabled is
  'This owner''s morning briefing switch. Combined with briefings_enabled.';
comment on column public.nextvo_zenitsu_call_preferences.evening_enabled is
  'This owner''s evening briefing switch. Combined with briefings_enabled.';

-- -------------------------------------------------------------------------------------
-- 1b. Briefing dispatch now honours the per-owner switches
--
-- `nextvo_dispatch_briefing_call` already existed (20261215100000) and already checked
-- `event_calls_enabled` and the daily ceiling. It is replaced here — same signature, same
-- returns — to also read the three per-owner briefing columns added above, so a phone
-- owner's "no briefings" switch actually stops their ring without touching the global
-- WhatsApp rule another owner depends on. Nothing else about the function changes: the
-- one-ring rule, the ceiling and the service-role guard are byte-for-byte the same.
-- -------------------------------------------------------------------------------------
create or replace function public.nextvo_dispatch_briefing_call(
  p_kind text,
  p_message text,
  p_reason text default null
)
returns table(outcome text, target_admin uuid, call_id uuid, detail text)
language plpgsql
security definer
set search_path = pg_catalog, public
as $briefcall2$
declare
  v_admin record;
  v_prefs public.nextvo_zenitsu_call_preferences;
  v_calls_today integer;
  v_session public.nextvo_call_sessions;
  v_call_id uuid;
  v_message text := left(trim(coalesce(p_message, '')), 8000);
  v_reason text := coalesce(nullif(left(trim(coalesce(p_reason, '')), 200), ''), 'Zenitsu is calling.');
  v_lagos_day date := (now() at time zone 'Africa/Lagos')::date;
  v_enabled boolean;
begin
  if coalesce(auth.role(), '') <> 'service_role' then
    raise exception 'Service role required to dispatch calls' using errcode = '42501';
  end if;

  if p_kind not in ('morning', 'evening') then
    raise exception 'Unknown briefing kind.';
  end if;
  if v_message = '' then
    raise exception 'A briefing message is required.';
  end if;

  for v_admin in
    select distinct d.admin_id as admin_id
    from public.nextvo_push_devices d
    where d.active
  loop
    insert into public.nextvo_zenitsu_call_preferences (admin_id) values (v_admin.admin_id)
    on conflict (admin_id) do nothing;
    select * into v_prefs
    from public.nextvo_zenitsu_call_preferences
    where admin_id = v_admin.admin_id;

    if not v_prefs.event_calls_enabled then
      return query select 'suppressed'::text, v_admin.admin_id::uuid, null::uuid, 'disabled'::text;
      continue;
    end if;

    v_enabled := case p_kind
      when 'morning' then v_prefs.briefings_enabled and v_prefs.morning_enabled
      else v_prefs.briefings_enabled and v_prefs.evening_enabled
    end;
    if not v_enabled then
      return query select 'suppressed'::text, v_admin.admin_id::uuid, null::uuid, 'briefing_disabled'::text;
      continue;
    end if;

    select count(*) into v_calls_today
    from public.nextvo_call_sessions
    where admin_id = v_admin.admin_id
      and direction = 'incoming'
      and status in ('ringing', 'connecting', 'active', 'ended', 'declined', 'missed')
      and (started_at at time zone 'Africa/Lagos')::date = v_lagos_day;

    if v_calls_today >= v_prefs.max_calls_per_day then
      return query select 'suppressed'::text, v_admin.admin_id::uuid, null::uuid, 'day_cap'::text;
      continue;
    end if;

    select * into v_session
    from public.nextvo_call_sessions s
    where s.admin_id = v_admin.admin_id and s.status = 'ringing'
    limit 1;
    if v_session.id is not null then
      return query select 'deferred'::text, v_admin.admin_id::uuid, null::uuid, 'another call is ringing'::text;
      continue;
    end if;

    select * into v_session
    from public.nextvo_call_sessions s
    where s.admin_id = v_admin.admin_id and s.ended_at is null
    limit 1;
    if v_session.id is not null then
      return query select 'suppressed'::text, v_admin.admin_id::uuid, null::uuid, 'a call is already in progress'::text;
      continue;
    end if;

    insert into public.nextvo_call_sessions (
      admin_id, status, direction, ring_reason, opening_message, ring_expires_at
    ) values (
      v_admin.admin_id,
      'ringing',
      'incoming',
      v_reason,
      v_message,
      now() + (v_prefs.ring_seconds || ' seconds')::interval
    )
    returning id into v_call_id;

    return query select 'ringing'::text, v_admin.admin_id::uuid, v_call_id, null::text;
  end loop;
end;
$briefcall2$;
revoke all on function public.nextvo_dispatch_briefing_call(text,text,text) from public, anon, authenticated;
grant execute on function public.nextvo_dispatch_briefing_call(text,text,text) to service_role;

-- -------------------------------------------------------------------------------------
-- 2. Durable briefing state
--
-- One row per (admin, kind, Lagos day). The unique key is what makes a retried cron a
-- no-op instead of a second briefing: the second insert conflicts and the existing row
-- is returned.
-- -------------------------------------------------------------------------------------
create table if not exists public.nextvo_mobile_briefings (
  id uuid primary key default gen_random_uuid(),
  admin_id uuid not null references auth.users(id) on delete cascade,
  kind text not null check (kind in ('morning', 'evening')),
  -- The Lagos calendar day this briefing belongs to, so a 23:59 briefing is not the
  -- same row as the 00:01 briefing the next morning.
  for_date date not null,
  status text not null default 'SCHEDULED'
    check (status in (
      'SCHEDULED', 'GENERATED', 'DELIVERY_PENDING', 'DELIVERED', 'EXPIRED',
      'RECOVERY_PENDING', 'RECOVERED', 'HANDLED'
    )),
  -- The generated text, present from GENERATED onwards. Capped at the turn limit
  -- (8000) because the answered call's opening turn is stored in nextvo_call_turns.
  message text check (message is null or length(message) <= 8000),
  reason text check (reason is null or length(reason) <= 200),
  -- The ringing call this briefing produced, if any.
  call_id uuid references public.nextvo_call_sessions(id) on delete set null,
  -- Why the delivery expired or was suppressed: 'no_device', 'disabled', 'day_cap',
  -- 'quiet', 'ring_missed', ... Kept as text so the vocabulary can grow.
  last_reason text,
  attempts integer not null default 0 check (attempts >= 0),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  delivered_at timestamptz,
  handled_at timestamptz,
  unique (admin_id, kind, for_date)
);

create index if not exists nextvo_mobile_briefings_due_idx
  on public.nextvo_mobile_briefings(admin_id, status, for_date)
  where status in ('SCHEDULED', 'GENERATED', 'DELIVERY_PENDING', 'EXPIRED', 'RECOVERY_PENDING');
create index if not exists nextvo_mobile_briefings_admin_idx
  on public.nextvo_mobile_briefings(admin_id, for_date desc);

alter table public.nextvo_mobile_briefings enable row level security;

-- Read-only to the owner, and only their own rows. The state is written by definer
-- functions (server) so a browser cannot mark its own briefing DELIVERED.
drop policy if exists "nextvo admins read their briefings" on public.nextvo_mobile_briefings;
create policy "nextvo admins read their briefings" on public.nextvo_mobile_briefings
  for select to authenticated
  using (public.nextvo_is_admin() and admin_id = auth.uid());

revoke all on public.nextvo_mobile_briefings from anon;
grant select on public.nextvo_mobile_briefings to authenticated;

-- -------------------------------------------------------------------------------------
-- 3. Server-side reminders
--
-- Created by the assistant when the owner asks to be called later, and read by the
-- dispatcher which turns due rows into ringing calls. `client_key` is an optional
-- idempotency key the caller supplies so a retried save cannot create two reminders.
-- -------------------------------------------------------------------------------------
create table if not exists public.nextvo_mobile_reminders (
  id uuid primary key default gen_random_uuid(),
  admin_id uuid not null references auth.users(id) on delete cascade,
  -- When the owner asked to be rung. Stored so "you asked me at 14:02" has an answer.
  requested_at timestamptz not null default now(),
  -- The instant the reminder is due, in UTC. The dispatcher claims rows where this has
  -- passed and the status is still 'scheduled'.
  due_at timestamptz not null,
  -- What Zenitsu should say when the call is answered. Same 8000 cap as a briefing
  -- opening message for the same reason.
  message text not null check (length(message) between 1 and 8000),
  -- Short human label shown on the ringing screen, e.g. "Reminder: call the supplier".
  reason text check (reason is null or length(reason) <= 200),
  status text not null default 'scheduled'
    check (status in ('scheduled', 'claimed', 'ringing', 'completed', 'cancelled', 'failed')),
  -- The ringing call this reminder produced, if any.
  call_id uuid references public.nextvo_call_sessions(id) on delete set null,
  -- Optional caller-supplied idempotency key. Unique per admin when present.
  client_key text check (client_key is null or length(client_key) <= 120),
  last_reason text,
  attempts integer not null default 0 check (attempts >= 0),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  completed_at timestamptz,
  unique (admin_id, client_key)
);

create index if not exists nextvo_mobile_reminders_due_idx
  on public.nextvo_mobile_reminders(due_at)
  where status = 'scheduled';
create index if not exists nextvo_mobile_reminders_admin_idx
  on public.nextvo_mobile_reminders(admin_id, due_at desc);

alter table public.nextvo_mobile_reminders enable row level security;

-- Read-only to the owner. There is deliberately NO insert grant: a reminder's due time
-- has to be validated against the SERVER clock (a device clock can be minutes off) and
-- that validation lives in nextvo_reminder_create. A direct insert would be a way around
-- it, exactly as a direct insert into nextvo_push_devices would be a way around the
-- token-shape check. Claiming, completing and cancelling are definer functions too, so
-- the state machine and the call creation land atomically.
drop policy if exists "nextvo admins read their reminders" on public.nextvo_mobile_reminders;
create policy "nextvo admins read their reminders" on public.nextvo_mobile_reminders
  for select to authenticated
  using (public.nextvo_is_admin() and admin_id = auth.uid());

revoke all on public.nextvo_mobile_reminders from anon, authenticated;
grant select on public.nextvo_mobile_reminders to authenticated;

-- -------------------------------------------------------------------------------------
-- 4. Raising a reminder
--
-- Definer so the due time is validated against the server clock (a client clock can be
-- minutes off, and "in 10 minutes" computed on a wrong clock is a wrong reminder) and so
-- a duplicate client_key returns the existing row instead of raising.
-- -------------------------------------------------------------------------------------
create or replace function public.nextvo_reminder_create(
  p_due_at timestamptz,
  p_message text,
  p_reason text default null,
  p_client_key text default null
)
returns public.nextvo_mobile_reminders
language plpgsql
security definer
set search_path = pg_catalog, public
as $remcreate$
declare
  v_row public.nextvo_mobile_reminders;
  v_message text := left(trim(coalesce(p_message, '')), 8000);
  v_reason text := nullif(left(trim(coalesce(p_reason, '')), 200), '');
  v_key text := nullif(trim(coalesce(p_client_key, '')), '');
  v_due timestamptz;
begin
  if not public.nextvo_is_admin() then
    raise exception 'Administrator access required' using errcode = '42501';
  end if;

  if v_message = '' then
    raise exception 'A reminder message is required.';
  end if;

  if p_due_at is null then
    raise exception 'A reminder needs a due time.';
  end if;

  v_due := p_due_at;
  -- A due time in the past is a client-clock mistake, not a request to ring now. Clamp
  -- to a minute from now rather than refusing: the owner asked to be rung, and a clock
  -- that is a few seconds fast should not silently drop the request.
  if v_due < now() + interval '30 seconds' then
    v_due := now() + interval '1 minute';
  end if;

  -- A reminder further out than a week is almost certainly a typo ("at 9" typed as a
  -- date next year). Refused rather than stored, so it cannot wake someone in 2027.
  if v_due > now() + interval '7 days' then
    raise exception 'A reminder can be at most seven days away.';
  end if;

  if v_key is not null then
    select * into v_row
    from public.nextvo_mobile_reminders
    where admin_id = auth.uid() and client_key = v_key;
    if v_row.id is not null then
      return v_row;
    end if;
  end if;

  insert into public.nextvo_mobile_reminders (admin_id, due_at, message, reason, client_key)
  values (auth.uid(), v_due, v_message, v_reason, v_key)
  returning * into v_row;

  return v_row;
end;
$remcreate$;
revoke all on function public.nextvo_reminder_create(timestamptz,text,text,text) from public, anon;
grant execute on function public.nextvo_reminder_create(timestamptz,text,text,text) to authenticated;

-- -------------------------------------------------------------------------------------
-- 5. Cancelling a reminder
--
-- Only the owner, only their own, and only while it is still scheduled. A reminder that
-- is already ringing is left alone: the call screen's hang-up is the right control there.
-- -------------------------------------------------------------------------------------
create or replace function public.nextvo_reminder_cancel(p_id uuid)
returns public.nextvo_mobile_reminders
language plpgsql
security definer
set search_path = pg_catalog, public
as $remcancel$
declare
  v_row public.nextvo_mobile_reminders;
begin
  if not public.nextvo_is_admin() then
    raise exception 'Administrator access required' using errcode = '42501';
  end if;

  update public.nextvo_mobile_reminders
  set status = 'cancelled', updated_at = now(), last_reason = 'cancelled by owner'
  where id = p_id and admin_id = auth.uid() and status = 'scheduled'
  returning * into v_row;

  if v_row.id is null then
    select * into v_row from public.nextvo_mobile_reminders where id = p_id and admin_id = auth.uid();
    if v_row.id is null then
      raise exception 'That reminder does not exist.';
    end if;
    -- Already claimed, completed or cancelled: return it unchanged rather than raising,
    -- so a double-tap on cancel is idempotent.
    return v_row;
  end if;

  return v_row;
end;
$remcancel$;
revoke all on function public.nextvo_reminder_cancel(uuid) from public, anon;
grant execute on function public.nextvo_reminder_cancel(uuid) to authenticated;

-- -------------------------------------------------------------------------------------
-- 6. Claiming due reminders and turning them into ringing calls
--
-- The whole point of the table: one function that atomically claims due rows and rings,
-- reusing the exact same preference checks, daily ceiling and one-ring rule that event
-- and briefing calls use. Service-role only — a signed-in client must not be able to
-- make Zenitsu ring anybody, and the claim-and-ring must be one transaction so two
-- concurrent dispatchers cannot both ring the same reminder.
-- -------------------------------------------------------------------------------------
create or replace function public.nextvo_dispatch_due_reminders(
  p_batch integer default 10,
  p_now timestamptz default null
)
returns table(outcome text, reminder_id uuid, call_id uuid, detail text)
language plpgsql
security definer
set search_path = pg_catalog, public
as $remdispatch$
declare
  v_now timestamptz := coalesce(p_now, now());
  v_batch integer := least(greatest(coalesce(p_batch, 10), 1), 50);
  v_rem public.nextvo_mobile_reminders;
  v_prefs public.nextvo_zenitsu_call_preferences;
  v_calls_today integer;
  v_session public.nextvo_call_sessions;
  v_call_id uuid;
  v_lagos_day date := (v_now at time zone 'Africa/Lagos')::date;
  v_rec record;
begin
  if coalesce(auth.role(), '') <> 'service_role' then
    raise exception 'Service role required to dispatch reminders' using errcode = '42501';
  end if;

  for v_rec in
    select r.*
    from public.nextvo_mobile_reminders r
    where r.status = 'scheduled' and r.due_at <= v_now
    order by r.due_at asc
    limit v_batch
    for update skip locked
  loop
    v_rem := v_rec;

    -- Claim atomically. SKIP LOCKED above means a concurrent dispatcher is looking at
    -- different rows; this UPDATE is the second line of defence if it somehow got the
    -- same one.
    update public.nextvo_mobile_reminders
    set status = 'claimed', attempts = attempts + 1, updated_at = v_now
    where id = v_rem.id and status = 'scheduled'
    returning * into v_rem;

    if v_rem.id is null or v_rem.status <> 'claimed' then
      continue;
    end if;

    insert into public.nextvo_zenitsu_call_preferences (admin_id) values (v_rem.admin_id)
    on conflict (admin_id) do nothing;
    select * into v_prefs
    from public.nextvo_zenitsu_call_preferences
    where admin_id = v_rem.admin_id;

    -- Incoming calls may be switched off. A reminder the owner asked for is still a
    -- call, and the switch governs calls. The row is failed with the reason rather than
    -- left claimed forever.
    if not v_prefs.event_calls_enabled then
      update public.nextvo_mobile_reminders
      set status = 'failed', last_reason = 'disabled', updated_at = v_now
      where id = v_rem.id;
      return query select 'suppressed'::text, v_rem.id, null::uuid, 'disabled'::text;
      continue;
    end if;

    select count(*) into v_calls_today
    from public.nextvo_call_sessions
    where admin_id = v_rem.admin_id
      and direction = 'incoming'
      and status in ('ringing', 'connecting', 'active', 'ended', 'declined', 'missed')
      and (started_at at time zone 'Africa/Lagos')::date = v_lagos_day;

    if v_calls_today >= v_prefs.max_calls_per_day then
      update public.nextvo_mobile_reminders
      set status = 'failed', last_reason = 'day_cap', updated_at = v_now
      where id = v_rem.id;
      return query select 'suppressed'::text, v_rem.id, null::uuid, 'day_cap'::text;
      continue;
    end if;

    -- One ring at a time, and never over a live call — identical to the briefing rule.
    select * into v_session
    from public.nextvo_call_sessions s
    where s.admin_id = v_rem.admin_id and s.status = 'ringing'
    limit 1;
    if v_session.id is not null then
      -- Deferred, not failed: the next dispatcher pass will find it still due.
      update public.nextvo_mobile_reminders
      set status = 'scheduled', last_reason = 'another call is ringing', updated_at = v_now
      where id = v_rem.id;
      return query select 'deferred'::text, v_rem.id, null::uuid, 'another call is ringing'::text;
      continue;
    end if;

    select * into v_session
    from public.nextvo_call_sessions s
    where s.admin_id = v_rem.admin_id and s.ended_at is null
    limit 1;
    if v_session.id is not null then
      update public.nextvo_mobile_reminders
      set status = 'scheduled', last_reason = 'a call is already in progress', updated_at = v_now
      where id = v_rem.id;
      return query select 'deferred'::text, v_rem.id, null::uuid, 'a call is already in progress'::text;
      continue;
    end if;

    insert into public.nextvo_call_sessions (
      admin_id, status, direction, ring_reason, opening_message, ring_expires_at
    ) values (
      v_rem.admin_id,
      'ringing',
      'incoming',
      coalesce(nullif(v_rem.reason, ''), 'Zenitsu is calling about your reminder.'),
      v_rem.message,
      v_now + (v_prefs.ring_seconds || ' seconds')::interval
    )
    returning id into v_call_id;

    update public.nextvo_mobile_reminders
    set status = 'ringing', call_id = v_call_id, updated_at = v_now
    where id = v_rem.id;

    return query select 'ringing'::text, v_rem.id, v_call_id, null::text;
  end loop;
end;
$remdispatch$;
revoke all on function public.nextvo_dispatch_due_reminders(integer,timestamptz) from public, anon, authenticated;
grant execute on function public.nextvo_dispatch_due_reminders(integer,timestamptz) to service_role;

-- -------------------------------------------------------------------------------------
-- 7. Reminder lifecycle after the ring
--
-- A ringing reminder becomes COMPLETED when its call ends (answered or missed) and
-- FAILED if the call was declined. Hooked to the same session-status trigger that
-- writes call events, so every path that ends a call updates the reminder.
-- -------------------------------------------------------------------------------------
create or replace function public.nextvo_sync_reminder_on_call()
returns trigger
language plpgsql
security definer
set search_path = pg_catalog, public
as $remsync$
begin
  if new.status in ('ended', 'failed', 'declined', 'missed') and new.ended_at is not null then
    update public.nextvo_mobile_reminders
    set status = case when new.status in ('ended', 'missed') then 'completed' else 'failed' end,
        last_reason = new.status,
        completed_at = coalesce(completed_at, now()),
        updated_at = now()
    where call_id = new.id and status = 'ringing';
  end if;
  return new;
end;
$remsync$;
revoke all on function public.nextvo_sync_reminder_on_call() from public, anon;

drop trigger if exists nextvo_reminder_sync on public.nextvo_call_sessions;
create trigger nextvo_reminder_sync
  after update of status on public.nextvo_call_sessions
  for each row execute function public.nextvo_sync_reminder_on_call();

-- -------------------------------------------------------------------------------------
-- 8. Briefing lifecycle functions
--
-- `nextvo_briefing_upsert` is how the cron records that a briefing was generated and
-- what it said. Idempotent on (admin, kind, day): a retried cron returns the existing
-- row. `nextvo_briefing_mark` moves a row through the state machine with validated
-- transitions, so the app never sees an impossible state.
-- -------------------------------------------------------------------------------------
create or replace function public.nextvo_briefing_upsert(
  p_admin_id uuid,
  p_kind text,
  p_for_date date,
  p_message text,
  p_reason text default null
)
returns public.nextvo_mobile_briefings
language plpgsql
security definer
set search_path = pg_catalog, public
as $briefupsert$
declare
  v_row public.nextvo_mobile_briefings;
  v_message text := left(trim(coalesce(p_message, '')), 8000);
begin
  if coalesce(auth.role(), '') <> 'service_role' then
    raise exception 'Service role required to record briefings' using errcode = '42501';
  end if;

  if p_kind not in ('morning', 'evening') then
    raise exception 'Unknown briefing kind.';
  end if;
  if p_admin_id is null then
    raise exception 'A briefing needs an owner.';
  end if;
  if v_message = '' then
    raise exception 'A briefing message is required.';
  end if;

  insert into public.nextvo_mobile_briefings (admin_id, kind, for_date, status, message, reason, updated_at)
  values (p_admin_id, p_kind, p_for_date, 'GENERATED', v_message,
          nullif(left(trim(coalesce(p_reason, '')), 200), ''), now())
  on conflict (admin_id, kind, for_date) do update
    set message = excluded.message,
        reason = excluded.reason,
        status = case
          when public.nextvo_mobile_briefings.status in ('SCHEDULED', 'GENERATED')
            then 'GENERATED'
          else public.nextvo_mobile_briefings.status
        end,
        updated_at = now()
  returning * into v_row;

  return v_row;
end;
$briefupsert$;
revoke all on function public.nextvo_briefing_upsert(uuid,text,date,text,text) from public, anon, authenticated;
grant execute on function public.nextvo_briefing_upsert(uuid,text,date,text,text) to service_role;

create or replace function public.nextvo_briefing_mark(
  p_id uuid,
  p_status text,
  p_reason text default null,
  p_call_id uuid default null
)
returns public.nextvo_mobile_briefings
language plpgsql
security definer
set search_path = pg_catalog, public
as $briefmark$
declare
  v_row public.nextvo_mobile_briefings;
  v_from text;
  v_reason text := nullif(left(trim(coalesce(p_reason, '')), 200), '');
begin
  if coalesce(auth.role(), '') <> 'service_role' then
    raise exception 'Service role required to update briefing state' using errcode = '42501';
  end if;

  if p_status not in (
    'SCHEDULED', 'GENERATED', 'DELIVERY_PENDING', 'DELIVERED', 'EXPIRED',
    'RECOVERY_PENDING', 'RECOVERED', 'HANDLED'
  ) then
    raise exception 'Unknown briefing state.';
  end if;

  select * into v_row from public.nextvo_mobile_briefings where id = p_id for update;
  if v_row.id is null then
    raise exception 'That briefing does not exist.';
  end if;
  v_from := v_row.status;

  -- Validated transitions. Anything else is refused rather than silently accepted, so
  -- the state the app reads is always one a human could explain.
  if not (
    (v_from = 'SCHEDULED'     and p_status in ('GENERATED', 'EXPIRED')) or
    (v_from = 'GENERATED'     and p_status in ('DELIVERY_PENDING', 'EXPIRED')) or
    (v_from = 'DELIVERY_PENDING' and p_status in ('DELIVERED', 'EXPIRED', 'RECOVERY_PENDING')) or
    (v_from = 'DELIVERED'     and p_status in ('HANDLED')) or
    (v_from = 'EXPIRED'       and p_status in ('RECOVERY_PENDING')) or
    (v_from = 'RECOVERY_PENDING' and p_status in ('RECOVERED', 'EXPIRED')) or
    (v_from = 'RECOVERED'     and p_status in ('HANDLED', 'DELIVERY_PENDING')) or
    (v_from = p_status)  -- idempotent re-mark
  ) then
    raise exception 'Briefing cannot move from % to %.', v_from, p_status;
  end if;

  update public.nextvo_mobile_briefings
  set status = p_status,
      reason = coalesce(v_reason, reason),
      call_id = coalesce(p_call_id, call_id),
      last_reason = coalesce(v_reason, last_reason),
      delivered_at = case when p_status = 'DELIVERED' then coalesce(delivered_at, now()) else delivered_at end,
      handled_at = case when p_status = 'HANDLED' then coalesce(handled_at, now()) else handled_at end,
      updated_at = now()
  where id = p_id
  returning * into v_row;

  return v_row;
end;
$briefmark$;
revoke all on function public.nextvo_briefing_mark(uuid,text,text,uuid) from public, anon, authenticated;
grant execute on function public.nextvo_briefing_mark(uuid,text,text,uuid) to service_role;

-- -------------------------------------------------------------------------------------
-- 9. Reading briefings back for the phone
--
-- The app's Home and Notifications surfaces need "what is due, what did I miss".
-- Scoped to auth.uid() like every other mobile read; null-safe so a guessed id cannot
-- confirm existence.
-- -------------------------------------------------------------------------------------
create or replace function public.nextvo_briefing_history(
  p_limit integer default 20
)
returns table(
  id uuid,
  kind text,
  for_date date,
  status text,
  message text,
  reason text,
  call_id uuid,
  created_at timestamptz,
  updated_at timestamptz,
  delivered_at timestamptz,
  handled_at timestamptz
)
language plpgsql
stable
security definer
set search_path = pg_catalog, public
as $briefhist$
declare
  v_limit integer := least(greatest(coalesce(p_limit, 20), 1), 100);
begin
  if not public.nextvo_is_admin() then
    raise exception 'Administrator access required' using errcode = '42501';
  end if;

  return query
    select b.id, b.kind, b.for_date, b.status, b.message, b.reason, b.call_id,
           b.created_at, b.updated_at, b.delivered_at, b.handled_at
    from public.nextvo_mobile_briefings b
    where b.admin_id = auth.uid()
    order by b.for_date desc, b.created_at desc
    limit v_limit;
end;
$briefhist$;
revoke all on function public.nextvo_briefing_history(integer) from public, anon;
grant execute on function public.nextvo_briefing_history(integer) to authenticated;

-- -------------------------------------------------------------------------------------
-- 10. Reading reminders back for the phone
-- -------------------------------------------------------------------------------------
create or replace function public.nextvo_reminder_history(
  p_limit integer default 20,
  p_include_completed boolean default true
)
returns table(
  id uuid,
  due_at timestamptz,
  requested_at timestamptz,
  message text,
  reason text,
  status text,
  call_id uuid,
  last_reason text,
  created_at timestamptz,
  updated_at timestamptz,
  completed_at timestamptz
)
language plpgsql
stable
security definer
set search_path = pg_catalog, public
as $remhist$
declare
  v_limit integer := least(greatest(coalesce(p_limit, 20), 1), 100);
begin
  if not public.nextvo_is_admin() then
    raise exception 'Administrator access required' using errcode = '42501';
  end if;

  return query
    select r.id, r.due_at, r.requested_at, r.message, r.reason, r.status, r.call_id,
           r.last_reason, r.created_at, r.updated_at, r.completed_at
    from public.nextvo_mobile_reminders r
    where r.admin_id = auth.uid()
      and (p_include_completed or r.status in ('scheduled', 'claimed', 'ringing'))
    order by r.due_at desc
    limit v_limit;
end;
$remhist$;
revoke all on function public.nextvo_reminder_history(integer,boolean) from public, anon;
grant execute on function public.nextvo_reminder_history(integer,boolean) to authenticated;
