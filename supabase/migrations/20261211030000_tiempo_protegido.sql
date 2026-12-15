begin;
set local lock_timeout = '5s';

create table public.protected_time (
    id uuid primary key default gen_random_uuid(),
    owner_id uuid not null default auth.uid() references public.account_profiles(id) on delete cascade,
    day_of_week integer not null check (day_of_week between 0 and 7),
    start_time time not null,
    end_time time not null,
    check (start_time < time '24:00' and end_time < time '24:00' and start_time <> end_time),
    unique (owner_id, day_of_week, start_time, end_time)
);
alter table public.protected_time enable row level security;
revoke all on public.protected_time from anon, authenticated;
grant select, delete, insert (day_of_week, start_time, end_time) on public.protected_time to authenticated;
create policy protected_time_owner on public.protected_time for all to authenticated
    using (owner_id = (select auth.uid())) with check (owner_id = (select auth.uid()));

create or replace function private.person_busy_windows(person uuid, zone text, since timestamptz, until_time timestamptz)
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
    where greatest(starts_at, since) < least(ends_at, until_time)
    union all
    select tstzrange(greatest(local_start, since), least(local_end, until_time), '[)')
    from public.protected_time t
    cross join lateral generate_series(
        ((since at time zone zone)::date - 1)::timestamp,
        (until_time at time zone zone)::date::timestamp,
        interval '1 day'
    ) days
    cross join lateral (values (days::date)) d(day)
    cross join lateral (values (
        (d.day + t.start_time) at time zone zone,
        (d.day + case when t.end_time <= t.start_time then 1 else 0 end + t.end_time) at time zone zone
    )) limits(local_start, local_end)
    where t.owner_id = person and t.day_of_week in (0, extract(isodow from d.day)::integer)
      and greatest(local_start, since) < least(local_end, until_time);
$$;
revoke all on function private.person_busy_windows(uuid, text, timestamptz, timestamptz) from public, anon, authenticated;

commit;
