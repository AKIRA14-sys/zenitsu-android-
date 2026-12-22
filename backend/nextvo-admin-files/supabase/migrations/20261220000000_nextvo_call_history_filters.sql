-- Server-side direction and status filters for the phone's call history.
--
-- The old signature paged over the whole of the owner's history and left the client to
-- filter the page it received. With the page capped at 100 rows that is not a filter on
-- history: the "Missed" chip could only ever speak about the calls that happened to sit
-- in the window it was handed, and an empty result meant "none in this page", which the
-- screen then reported as "no missed calls".
--
-- The filters belong where the scoping already lives — inside the function, before
-- limit/offset — so a filtered page is a page of matches drawn from the full history.
-- The old three-parameter function is replaced rather than overloaded, so there is one
-- implementation of the scoping, the search and now the filters to keep in step.

drop function if exists public.nextvo_call_history_mobile(text, integer, integer);

create or replace function public.nextvo_call_history_mobile(
  p_query text default null,
  p_limit integer default 30,
  p_offset integer default 0,
  p_direction text default null,
  p_status text default null
)
returns table(
  id uuid,
  status text,
  direction text,
  transport text,
  started_at timestamptz,
  ended_at timestamptz,
  ended_reason text,
  ring_reason text,
  note text,
  turn_count bigint,
  opening_line text,
  summary text,
  follow_ups jsonb
)
language plpgsql
stable
security definer
set search_path = pg_catalog, public
as $mobile_history$
declare
  v_limit integer := least(greatest(coalesce(p_limit, 30), 1), 100);
  v_offset integer := greatest(coalesce(p_offset, 0), 0);
  v_query text := nullif(trim(coalesce(p_query, '')), '');
  v_direction text := nullif(trim(coalesce(p_direction, '')), '');
  v_status text := nullif(trim(coalesce(p_status, '')), '');
begin
  if not public.nextvo_is_admin() then
    raise exception 'Administrator access required' using errcode = '42501';
  end if;

  -- An unknown value matches nothing rather than everything: a typo in the client
  -- must never widen a filtered list back into the unfiltered one.
  if v_direction is not null and v_direction not in ('incoming', 'outgoing') then
    return;
  end if;
  if v_status is not null and v_status not in
     ('ringing', 'connecting', 'active', 'ended', 'failed', 'declined', 'missed') then
    return;
  end if;

  return query
    select s.id, s.status, s.direction, s.transport, s.started_at, s.ended_at, s.ended_reason,
           s.ring_reason, s.note,
           (select count(*) from public.nextvo_call_turns t where t.session_id = s.id),
           (select t.content from public.nextvo_call_turns t
             where t.session_id = s.id order by t.seq limit 1),
           sum.summary,
           coalesce(sum.follow_ups, '[]'::jsonb)
    from public.nextvo_call_sessions s
    left join public.nextvo_call_summaries sum on sum.session_id = s.id
    where s.admin_id = auth.uid()
      and (v_direction is null or s.direction = v_direction)
      and (v_status is null or s.status = v_status)
      and (
        v_query is null
        or coalesce(s.note, '') ilike '%' || v_query || '%'
        or coalesce(s.ring_reason, '') ilike '%' || v_query || '%'
        or coalesce(sum.summary, '') ilike '%' || v_query || '%'
        or exists (
          select 1 from public.nextvo_call_turns t
          where t.session_id = s.id and t.content ilike '%' || v_query || '%'
        )
      )
    order by s.started_at desc
    limit v_limit offset v_offset;
end;
$mobile_history$;
revoke all on function public.nextvo_call_history_mobile(text,integer,integer,text,text) from public, anon;
grant execute on function public.nextvo_call_history_mobile(text,integer,integer,text,text) to authenticated;
