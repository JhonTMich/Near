begin;
set local lock_timeout = '5s';

alter table public.connection_preferences add column availability_only boolean not null default false;

create or replace function private.connection_shares(target uuid, kind text) returns boolean
language sql stable security definer set search_path = '' as $$
    select auth.uid() is not null and target <> auth.uid() and exists (
        select 1 from public.person_connections c
        left join public.connection_preferences p on p.connection_id = c.id and p.owner_id = target
        where c.person_a = least(target, auth.uid()) and c.person_b = greatest(target, auth.uid())
          and case kind when 'schedule' then coalesce(p.share_schedule and not p.availability_only, true)
                        when 'availability' then coalesce(p.share_schedule or p.availability_only, true)
                        when 'status' then coalesce(p.share_status, true)
                        else false end);
$$;

-- Returns only the union of occupied intervals in the existing seven-day horizon.
-- Separate adjacent activities look like one busy period.
create function private.person_busy_windows(person uuid, zone text, since timestamptz, until_time timestamptz)
returns setof tstzrange language sql stable security definer set search_path = '' as $$
    with occurrences as (
        select ((d.day + o.start_time) at time zone zone) as starts_at,
               ((d.day + case when o.ends_next_day then 1 else 0 end + o.end_time) at time zone zone) as ends_at
        from public.effective_personal_schedule s
        cross join lateral generate_series(
            ((since at time zone zone)::date - 1)::timestamp,
            (until_time at time zone zone)::date::timestamp,
            interval '1 day'
        ) days
        cross join lateral (values (days::date)) d(day)
        cross join lateral private.schedule_starts_on(
            jsonb_populate_record(null::public.personal_schedule, to_jsonb(s)), d.day
        ) o
        where s.user_id = person
          and (s.source_owner_id is null or private.connection_shares_between(s.source_owner_id, person))
          and (s.one_off_date is not null
               or s.occurrence_exceptions ? to_char(o.original_date, 'YYYY-MM-DD')
               or not private.schedule_paused(person, o.original_date))
    )
    select tstzrange(greatest(starts_at, since), least(ends_at, until_time), '[)')
    from occurrences
    where greatest(starts_at, since) < least(ends_at, until_time);
$$;
revoke all on function private.person_busy_windows(uuid, text, timestamptz, timestamptz) from public, anon, authenticated;

create function public.common_busy_windows(contact_id uuid)
returns table(viewer_zone text, contact_zone text, busy jsonb)
language sql stable security definer set search_path = '' as $$
    select me.timezone, me.timezone,
           coalesce((select jsonb_agg(jsonb_build_object('start', lower(span), 'end', upper(span)) order by lower(span))
               from unnest((
                   select range_agg(period) from (
                       select w as period from private.person_busy_windows(me.id, me.timezone, now(), horizon.until_time) w
                       union all
                       select w as period from private.person_busy_windows(contact.id, contact.timezone, now(), horizon.until_time) w
                   ) windows
               )) span), '[]'::jsonb)
    from public.account_profiles me
    join public.account_profiles contact on contact.id = contact_id
    cross join lateral (values (((now() at time zone me.timezone)::date + 7)::timestamp at time zone me.timezone)) horizon(until_time)
    where me.id = auth.uid()
      and private.connection_shares(contact.id, 'availability')
      and exists (
          select 1 from public.person_connections c
          left join public.connection_preferences p on p.connection_id = c.id and p.owner_id = me.id
          where c.person_a = least(me.id, contact.id) and c.person_b = greatest(me.id, contact.id)
            and coalesce(p.share_schedule or p.availability_only, true)
      );
$$;
revoke all on function public.common_busy_windows(uuid) from public, anon;
grant execute on function public.common_busy_windows(uuid) to authenticated;
commit;
