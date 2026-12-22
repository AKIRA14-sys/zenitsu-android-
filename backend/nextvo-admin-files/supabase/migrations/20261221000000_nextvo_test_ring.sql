-- A ring the owner asks for himself: Settings → "Test incoming call".
--
-- It builds the same row an event-driven ring builds — a `ringing` session with an
-- expiry and an opening line — so the phone's existing poll, the full-screen
-- notification and the answer/decline screen all exercise the production path. A
-- preview that inserted nothing would prove nothing: the thing worth testing is the
-- one the dispatcher actually produces.
--
-- The caller's identity comes from auth.uid(), never from the request body, and the
-- function is definer because the owner has no INSERT on nextvo_call_sessions by
-- design — a client that could insert a session could invent a call.

create or replace function public.nextvo_test_ring(p_reason text default null)
returns uuid
language plpgsql
security definer
set search_path = pg_catalog, public
as $test_ring$
declare
  v_prefs public.nextvo_zenitsu_call_preferences;
  v_live uuid;
  v_calls_today integer;
  v_id uuid;
  v_address text;
  v_message text;
  v_reason text := nullif(trim(coalesce(p_reason, '')), '');
  v_lagos_day date := (now() at time zone 'Africa/Lagos')::date;
begin
  if not public.nextvo_is_admin() then
    raise exception 'Administrator access required' using errcode = '42501';
  end if;

  insert into public.nextvo_zenitsu_call_preferences (admin_id) values (auth.uid())
  on conflict (admin_id) do nothing;
  select * into v_prefs
    from public.nextvo_zenitsu_call_preferences
   where admin_id = auth.uid();

  -- The same switch the event dispatcher obeys. A phone whose incoming calls are off
  -- must not ring for a test either, or the button would report a state the real path
  -- would never reach.
  if not v_prefs.event_calls_enabled then
    raise exception 'Incoming calls are switched off for this phone' using errcode = 'P0001';
  end if;

  -- One ring at a time, exactly as the dispatcher enforces.
  select id into v_live
    from public.nextvo_call_sessions
   where admin_id = auth.uid()
     and status in ('ringing', 'connecting', 'active')
   order by started_at desc
   limit 1;

  if v_live is not null then
    return v_live;
  end if;

  -- The per-owner ceiling, counted over the same statuses the dispatcher counts.
  select count(*) into v_calls_today
    from public.nextvo_call_sessions
   where admin_id = auth.uid()
     and direction = 'incoming'
     and status in ('ringing', 'connecting', 'active', 'ended', 'declined', 'missed')
     and (started_at at time zone 'Africa/Lagos')::date = v_lagos_day;

  if v_calls_today >= v_prefs.max_calls_per_day then
    raise exception 'The daily call limit has been reached' using errcode = 'P0001';
  end if;

  -- The salutation comes from the owner's settings when it is set, and is "Sir"
  -- otherwise — the same rule the event dispatcher uses, so the test call sounds like
  -- a real one rather than like a different feature.
  select nullif(trim(s.value->>'addressAs'), '')
    into v_address
    from public.nextvo_store_settings s
   where s.key = 'zenitsu';

  v_message := format(
    '%s, this is a test call placed from your phone''s settings. Nothing has happened on the storefront. I only wanted you to hear the ring and see the screen, so you know a real call will look like this. Say anything to end the call.',
    coalesce(v_address, 'Sir')
  );

  insert into public.nextvo_call_sessions (
    admin_id, status, direction, ring_reason, opening_message, ring_expires_at
  ) values (
    auth.uid(),
    'ringing',
    'incoming',
    coalesce(v_reason, 'Test incoming call'),
    v_message,
    now() + (v_prefs.ring_seconds || ' seconds')::interval
  )
  returning id into v_id;

  return v_id;
end;
$test_ring$;

revoke all on function public.nextvo_test_ring(text) from public, anon;
grant execute on function public.nextvo_test_ring(text) to authenticated;
