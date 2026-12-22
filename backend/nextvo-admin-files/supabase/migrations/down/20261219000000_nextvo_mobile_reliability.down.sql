-- =====================================================================================
-- Rollback for 20261219000000_nextvo_mobile_reliability.sql
--
-- Not applied by Supabase (it lives outside the migrations directory). Run it only when
-- the durable briefing state, server-side reminders and configurable briefing hours are
-- being removed on purpose. It drops the objects the migration created, removes the two
-- preference columns, and touches no call session, turn, conversation or approval.
--
-- The reminder-sync trigger is dropped before the function it calls.
-- =====================================================================================

begin;

drop trigger if exists nextvo_reminder_sync on public.nextvo_call_sessions;
drop function if exists public.nextvo_sync_reminder_on_call();

-- Restore nextvo_dispatch_briefing_call to the definition from 20261215100000, which
-- does not reference the per-owner briefing columns being removed below. Same signature,
-- so nothing that calls it has to change.
create or replace function public.nextvo_dispatch_briefing_call(
  p_kind text,
  p_message text,
  p_reason text default null
)
returns table(outcome text, target_admin uuid, call_id uuid, detail text)
language plpgsql
security definer
set search_path = pg_catalog, public
as $briefcall_down$
declare
  v_admin record;
  v_prefs public.nextvo_zenitsu_call_preferences;
  v_calls_today integer;
  v_session public.nextvo_call_sessions;
  v_call_id uuid;
  v_message text := left(trim(coalesce(p_message, '')), 8000);
  v_reason text := coalesce(nullif(left(trim(coalesce(p_reason, '')), 200), ''), 'Zenitsu is calling.');
  v_lagos_day date := (now() at time zone 'Africa/Lagos')::date;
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
$briefcall_down$;
revoke all on function public.nextvo_dispatch_briefing_call(text,text,text) from public, anon, authenticated;
grant execute on function public.nextvo_dispatch_briefing_call(text,text,text) to service_role;

drop function if exists public.nextvo_reminder_history(integer,boolean);
drop function if exists public.nextvo_briefing_history(integer);
drop function if exists public.nextvo_briefing_mark(uuid,text,text,uuid);
drop function if exists public.nextvo_briefing_upsert(uuid,text,date,text,text);
drop function if exists public.nextvo_dispatch_due_reminders(integer,timestamptz);
drop function if exists public.nextvo_reminder_cancel(uuid);
drop function if exists public.nextvo_reminder_create(timestamptz,text,text,text);

drop policy if exists "nextvo admins raise reminders" on public.nextvo_mobile_reminders;
drop policy if exists "nextvo admins read their reminders" on public.nextvo_mobile_reminders;
drop table if exists public.nextvo_mobile_reminders;

drop policy if exists "nextvo admins read their briefings" on public.nextvo_mobile_briefings;
drop table if exists public.nextvo_mobile_briefings;

alter table public.nextvo_zenitsu_call_preferences
  drop column if exists evening_enabled;
alter table public.nextvo_zenitsu_call_preferences
  drop column if exists morning_enabled;
alter table public.nextvo_zenitsu_call_preferences
  drop column if exists briefings_enabled;
alter table public.nextvo_zenitsu_call_preferences
  drop column if exists evening_hour;
alter table public.nextvo_zenitsu_call_preferences
  drop column if exists morning_hour;

commit;
