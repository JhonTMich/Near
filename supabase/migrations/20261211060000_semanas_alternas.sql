begin;
set local lock_timeout = '5s';
set local search_path = pg_catalog, extensions, public;

-- Week A starts on the same Monday in every schedule's own time zone.
create function private.schedule_cycle_week(day date) returns integer
language sql immutable strict set search_path = '' as $$
    select ((floor((day - date '2026-12-07') / 7.0)::integer % 2 + 2) % 2) + 1;
$$;
revoke all on function private.schedule_cycle_week(date) from public, anon;

create function private.fortnight_span(weekday integer, begins time, finishes time, overnight boolean, cycle integer)
returns nummultirange language sql immutable strict set search_path = '' as $$
    select coalesce(range_agg(part), '{}'::nummultirange)
    from (values (1, 0), (2, 604800)) weeks(week, offset_seconds)
    cross join lateral (values (
        offset_seconds + (weekday - 1) * 86400 + extract(epoch from begins),
        offset_seconds + (weekday - 1) * 86400 + extract(epoch from finishes) +
            case when overnight then 86400 else 0 end
    )) bounds(lo, hi)
    cross join lateral (values
        (numrange(lo, greatest(lo, least(hi, 1209600)), '[)')),
        (numrange(0, greatest(hi - 1209600, 0), '[)'))
    ) ranges(part)
    where cycle = 0 or cycle = week;
$$;
revoke all on function private.fortnight_span(integer, time, time, boolean, integer) from public, anon;
grant execute on function private.fortnight_span(integer, time, time, boolean, integer) to authenticated;

alter table public.personal_schedule
    add column cycle_week integer not null default 0 check (cycle_week in (0, 1, 2)),
    add constraint schedule_cycle_repeating check (one_off_date is null or cycle_week = 0);
grant insert (cycle_week), update (cycle_week) on public.personal_schedule to authenticated;

alter table public.personal_schedule
    add column fortnight_span nummultirange generated always as
        (private.fortnight_span(day_of_week, start_time, end_time, ends_next_day, cycle_week)) stored,
    drop constraint personal_schedule_no_conflicting_overlap,
    add constraint personal_schedule_no_conflicting_overlap exclude using gist (
        user_id with =, coalesce(one_off_date, date '1900-01-01') with =, fortnight_span with &&,
        int4range(case when category = 'work' then 1 else 0 end,
            case when category = 'university' and modality = 'virtual' then 1 else 2 end, '[)') with &&
    );

create or replace function private.schedule_starts_on(s public.personal_schedule, local_date date)
returns table (original_date date, start_time time, end_time time, ends_next_day boolean)
language sql immutable security invoker set search_path = '' as $$
    select local_date, s.start_time, s.end_time, s.ends_next_day
    where s.day_of_week = extract(isodow from local_date)::int
      and (s.one_off_date is null or s.one_off_date = local_date)
      and (s.cycle_week = 0 or s.cycle_week = private.schedule_cycle_week(local_date))
      and not (s.occurrence_exceptions ? to_char(local_date, 'YYYY-MM-DD'))
    union all
    select e.key::date, (e.value->>'start_time')::time, (e.value->>'end_time')::time,
           (e.value->>'ends_next_day')::boolean
    from jsonb_each(s.occurrence_exceptions) e
    where e.value->>'date' = to_char(local_date, 'YYYY-MM-DD');
$$;
revoke all on function private.schedule_starts_on(public.personal_schedule, date) from public, anon, authenticated;

create or replace view public.effective_personal_schedule with (security_invoker = true) as
select s.id, s.user_id, s.day_of_week, s.start_time, s.end_time, s.title,
    s.location, s.category, s.modality, s.ends_next_day, s.occurrence_exceptions,
    s.one_off_date, null::uuid as source_id, null::uuid as source_owner_id,
    false as followed_customized, s.travel_minutes, s.cycle_week
from public.personal_schedule s
union all
select a.id, r.follower_id, edited.day_of_week, edited.start_time, edited.end_time,
    edited.title, edited.location, edited.category, edited.modality, edited.ends_next_day,
    (case when edited.day_of_week = s.day_of_week then s.occurrence_exceptions else '{}'::jsonb end)
        || a.occurrence_changes,
    s.one_off_date, s.id, s.user_id, a.customization <> '{}'::jsonb or a.occurrence_changes <> '{}'::jsonb,
    0 as travel_minutes, s.cycle_week
from public.followed_schedule_activities a
join public.schedule_follow_requests r on r.id = a.request_id and r.approved
join public.personal_schedule s on s.id = a.source_id and s.user_id = r.leader_id
cross join lateral jsonb_populate_record(s, a.customization - array['id', 'user_id', 'one_off_date', 'occurrence_exceptions', 'weekly_span']) edited;

create or replace function private.end_schedule_follow(request_id uuid, keep_all boolean)
returns void language plpgsql security definer set search_path = '' as $$
declare
    caller uuid := auth.uid();
    request public.schedule_follow_requests;
    today date;
begin
    select * into request from public.schedule_follow_requests r
    where r.id = end_schedule_follow.request_id and r.follower_id = caller
    for update;
    if not found then return; end if;

    if request.approved and not private.connection_shares(request.leader_id, 'schedule') then
        raise exception 'The source schedule is no longer shared' using errcode = 'FM006';
    end if;
    if request.approved then
        select (now() at time zone p.timezone)::date into today
        from public.account_profiles p where p.id = caller;
        insert into public.personal_schedule (
            id, user_id, day_of_week, start_time, end_time, title, location, category,
            modality, ends_next_day, one_off_date, cycle_week, occurrence_exceptions
        )
        select a.id, caller, edited.day_of_week, edited.start_time, edited.end_time,
            edited.title, edited.location, edited.category, edited.modality, edited.ends_next_day,
            s.one_off_date, s.cycle_week,
            (case when edited.day_of_week = s.day_of_week then s.occurrence_exceptions else '{}'::jsonb end)
                || a.occurrence_changes
        from public.followed_schedule_activities a
        join public.personal_schedule s on s.id = a.source_id and s.user_id = request.leader_id
        cross join lateral jsonb_populate_record(s, a.customization - array['id', 'user_id', 'one_off_date', 'occurrence_exceptions', 'weekly_span']) edited
        where a.request_id = request.id
            and (s.one_off_date is null or s.one_off_date >= today)
            and (keep_all or a.customization <> '{}'::jsonb or a.occurrence_changes <> '{}'::jsonb);
    end if;

    delete from public.schedule_follow_requests r where r.id = request.id;
end;
$$;

create or replace function private.check_weekly_against_moved_occurrences() returns trigger
language plpgsql security definer set search_path = '' as $$
declare
    today date;
begin
    if tg_op = 'UPDATE' and
        row(old.user_id, old.day_of_week, old.start_time, old.end_time, old.ends_next_day, old.category, old.modality, old.cycle_week)
        is not distinct from
        row(new.user_id, new.day_of_week, new.start_time, new.end_time, new.ends_next_day, new.category, new.modality, new.cycle_week)
    then
        return new;
    end if;
    select (now() at time zone p.timezone)::date into today from public.account_profiles p where p.id = new.user_id;

    if exists (
        select 1 from public.personal_schedule other
        cross join lateral jsonb_each(other.occurrence_exceptions) e
        cross join lateral (
            select (e.value->>'date')::date as date,
                   (e.value->>'start_time')::time as starts,
                   (e.value->>'end_time')::time as ends,
                   (e.value->>'ends_next_day')::boolean as overnight
        ) moved
        cross join generate_series(-1, 1) offset_day
        cross join lateral private.schedule_starts_on(new, moved.date + offset_day) candidate
        where other.user_id = new.user_id and moved.date >= today - 1
          and (other.id <> new.id or e.key::date <> candidate.original_date)
          and not (
              (new.category = 'work' and other.category = 'university' and other.modality = 'virtual')
              or (other.category = 'work' and new.category = 'university' and new.modality = 'virtual')
          )
          and moved.date + moved.starts <
              (moved.date + offset_day + case when candidate.ends_next_day then 1 else 0 end) + candidate.end_time
          and (moved.date + offset_day) + candidate.start_time <
              (moved.date + case when moved.overnight then 1 else 0 end) + moved.ends
    ) then
        raise exception 'Weekly schedule overlaps a moved activity' using errcode = '23P01';
    end if;
    return new;
end;
$$;
create or replace function private.change_schedule_occurrence(
    schedule_id uuid, original_date date, action text, new_date date,
    new_start time, new_end time, new_overnight boolean
) returns setof public.personal_schedule
language plpgsql security definer set search_path = '' as $$
declare
    owner uuid := auth.uid();
    activity public.personal_schedule;
    today date;
    original_key text := to_char(original_date, 'YYYY-MM-DD');
    exceptions jsonb;
    replacement jsonb;
    effective_date date;
    effective_start time;
    effective_end time;
    effective_overnight boolean;
begin
    if owner is null then raise insufficient_privilege; end if;
    perform pg_advisory_xact_lock(hashtext('findme:schedule:' || owner::text));
    select s.* into activity from public.personal_schedule s where s.id = schedule_id and s.user_id = owner for update;
    if not found then raise insufficient_privilege; end if;

    select (now() at time zone p.timezone)::date into today from public.account_profiles p where p.id = owner;
    if original_date is null or original_date > today + 366
       or (original_date < today and coalesce((activity.occurrence_exceptions->original_key->>'date')::date, original_date) < today)
       or ((extract(isodow from original_date)::int <> activity.day_of_week
           or (activity.cycle_week <> 0 and activity.cycle_week <> private.schedule_cycle_week(original_date)))
           and not (activity.occurrence_exceptions ? original_key))
       or action is null or action not in ('cancel', 'move', 'restore') then
        raise exception 'Invalid occurrence date or action' using errcode = 'FM004';
    end if;

    select coalesce(jsonb_object_agg(e.key, e.value), '{}'::jsonb) into exceptions
    from jsonb_each(activity.occurrence_exceptions) e
    where greatest(e.key::date, coalesce((e.value->>'date')::date, e.key::date)) >= today - 1;
    exceptions := exceptions - original_key;

    if action = 'move' then
        if new_date is null or new_date < today or new_date > today + 366
           or new_start is null or new_end is null or new_overnight is null
           or new_start >= time '24:00'
           or (case when new_overnight then new_end > new_start else new_end <= new_start end) then
            raise exception 'Invalid replacement date or hours' using errcode = 'FM004';
        end if;
        replacement := jsonb_build_object('date', to_char(new_date, 'YYYY-MM-DD'),
            'start_time', new_start::text, 'end_time', new_end::text, 'ends_next_day', new_overnight);
        effective_date := new_date;
        effective_start := new_start;
        effective_end := new_end;
        effective_overnight := new_overnight;
    elsif action = 'restore' and extract(isodow from original_date)::int = activity.day_of_week
        and activity.cycle_week in (0, private.schedule_cycle_week(original_date)) then
        effective_date := original_date;
        effective_start := activity.start_time;
        effective_end := activity.end_time;
        effective_overnight := activity.ends_next_day;
    elsif action = 'cancel' then
        replacement := jsonb_build_object('cancelled', true);
    end if;

    -- Check every effective occurrence that can overlap this one, including overnight shifts.
    if effective_date is not null and exists (
        select 1 from public.personal_schedule other
        cross join generate_series(-1, 1) offset_day
        cross join lateral private.schedule_starts_on(other, effective_date + offset_day) candidate
        where other.user_id = owner
          and (other.id <> activity.id or candidate.original_date <> change_schedule_occurrence.original_date)
          and not (
              (activity.category = 'work' and other.category = 'university' and other.modality = 'virtual')
              or (other.category = 'work' and activity.category = 'university' and activity.modality = 'virtual')
          )
          and effective_date + effective_start <
              (effective_date + offset_day + case when candidate.ends_next_day then 1 else 0 end) + candidate.end_time
          and (effective_date + offset_day) + candidate.start_time <
              (effective_date + case when effective_overnight then 1 else 0 end) + effective_end
    ) then
        raise exception 'Overlapping dated occurrence' using errcode = '23P01';
    end if;

    if replacement is not null then
        if (select count(*) from jsonb_object_keys(exceptions)) >= 32 then
            raise exception 'Occurrence exception limit reached' using errcode = 'FM001';
        end if;
        exceptions := exceptions || jsonb_build_object(original_key, replacement);
    end if;
    return query update public.personal_schedule s set occurrence_exceptions = exceptions
        where s.id = schedule_id and s.user_id = owner returning s.*;
end;
$$;
create or replace function private.editable_schedule_fields(s public.personal_schedule)
returns jsonb language sql immutable security invoker set search_path = '' as $$
    select jsonb_build_array(s.day_of_week, s.start_time, s.end_time, s.title, s.location,
        s.category, s.modality, s.ends_next_day, s.one_off_date, coalesce(s.travel_minutes, 0), coalesce(s.cycle_week, 0));
$$;
revoke all on function private.editable_schedule_fields(public.personal_schedule) from public, anon;
grant execute on function private.editable_schedule_fields(public.personal_schedule) to authenticated;

create or replace function public.apply_pending_schedule_edit(account_id uuid, rows jsonb, baseline jsonb)
returns void language plpgsql security invoker set search_path = '' as $$
declare
    item public.personal_schedule;
    previous public.personal_schedule;
    current_row public.personal_schedule;
    raw_previous jsonb;
begin
    if auth.uid() is distinct from account_id or account_id is null then raise insufficient_privilege; end if;
    if jsonb_typeof(rows) is distinct from 'array' or jsonb_array_length(rows) not between 1 and 7
       or jsonb_typeof(baseline) is distinct from 'object' then raise invalid_parameter_value; end if;
    perform pg_advisory_xact_lock(hashtext('findme:schedule:' || account_id::text));
    for item in select * from jsonb_populate_recordset(null::public.personal_schedule, rows) loop
        if item.id is null then raise invalid_parameter_value; end if;
        select * into current_row from public.personal_schedule
        where id = item.id and user_id = account_id for update;
        raw_previous := baseline->(item.id::text);
        if found and private.editable_schedule_fields(current_row) = private.editable_schedule_fields(item) then
            continue;
        elsif found then
            if raw_previous is null then
                raise exception 'Schedule changed while offline' using errcode = 'FM009';
            end if;
            previous := jsonb_populate_record(null::public.personal_schedule, raw_previous);
            if private.editable_schedule_fields(previous) is distinct from private.editable_schedule_fields(current_row) then
                raise exception 'Schedule changed while offline' using errcode = 'FM009';
            end if;
            update public.personal_schedule set day_of_week = item.day_of_week, start_time = item.start_time,
                end_time = item.end_time, ends_next_day = item.ends_next_day, one_off_date = item.one_off_date,
                title = item.title, location = item.location, category = item.category, modality = item.modality,
                travel_minutes = coalesce(item.travel_minutes, 0), cycle_week = coalesce(item.cycle_week, 0)
            where id = item.id and user_id = account_id;
        elsif raw_previous is not null then
            raise exception 'Schedule changed while offline' using errcode = 'FM009';
        else
            insert into public.personal_schedule(id, user_id, day_of_week, start_time, end_time,
                title, location, category, modality, ends_next_day, one_off_date, travel_minutes, cycle_week)
            values (item.id, account_id, item.day_of_week, item.start_time, item.end_time,
                item.title, item.location, item.category, item.modality, item.ends_next_day,
                item.one_off_date, coalesce(item.travel_minutes, 0), coalesce(item.cycle_week, 0));
        end if;
    end loop;
end;
$$;
revoke all on function public.apply_pending_schedule_edit(uuid, jsonb, jsonb) from public, anon;
grant execute on function public.apply_pending_schedule_edit(uuid, jsonb, jsonb) to authenticated;
commit;
