-- Reverses 20261220000000: the direction and status filters come out and the original
-- three-parameter function goes back, so a rollback of this migration alone still leaves
-- the Call history screen working rather than leaving no history function at all.

drop function if exists public.nextvo_call_history_mobile(text, integer, integer, text, text);

create or replace function public.nextvo_call_history_mobile(
  p_query text default null,
  p_limit integer default 30,
  p_offset integer default 0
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
begin
  if not public.nextvo_is_admin() then
    raise exception 'Administrator access required' using errcode = '42501';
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
revoke all on function public.nextvo_call_history_mobile(text,integer,integer) from public, anon;
grant execute on function public.nextvo_call_history_mobile(text,integer,integer) to authenticated;
