begin;
set local lock_timeout = '5s';

alter table public.personal_schedule
    add column travel_minutes integer not null default 0,
    add constraint schedule_travel_minutes check (
        travel_minutes between 0 and 180 and (modality = 'presencial' or travel_minutes = 0)
    );
grant insert (travel_minutes), update (travel_minutes) on public.personal_schedule to authenticated;

create or replace view public.effective_personal_schedule with (security_invoker = true) as
select s.id, s.user_id, s.day_of_week, s.start_time, s.end_time, s.title,
    s.location, s.category, s.modality, s.ends_next_day, s.occurrence_exceptions,
    s.one_off_date, null::uuid as source_id, null::uuid as source_owner_id,
    false as followed_customized, s.travel_minutes
from public.personal_schedule s
union all
select a.id, r.follower_id, edited.day_of_week, edited.start_time, edited.end_time,
    edited.title, edited.location, edited.category, edited.modality, edited.ends_next_day,
    (case when edited.day_of_week = s.day_of_week then s.occurrence_exceptions else '{}'::jsonb end)
        || a.occurrence_changes,
    s.one_off_date, s.id, s.user_id, a.customization <> '{}'::jsonb or a.occurrence_changes <> '{}'::jsonb,
    0 as travel_minutes
from public.followed_schedule_activities a
join public.schedule_follow_requests r on r.id = a.request_id and r.approved
join public.personal_schedule s on s.id = a.source_id and s.user_id = r.leader_id
cross join lateral jsonb_populate_record(s, a.customization - array['id', 'user_id', 'one_off_date', 'occurrence_exceptions', 'weekly_span']) edited;

create or replace function private.person_busy_windows(person uuid, zone text, since timestamptz, until_time timestamptz)
returns setof tstzrange language sql stable security definer set search_path = '' as $$
    with occurrences as (
        select ((d.day + o.start_time) at time zone zone) - make_interval(mins => s.travel_minutes) as starts_at,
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
