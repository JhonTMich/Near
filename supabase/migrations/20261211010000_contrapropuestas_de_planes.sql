begin;
set local lock_timeout = '5s';

alter table public.plan_proposals
    add column change_by uuid,
    add column change_starts_at timestamptz,
    add column change_ends_at timestamptz;

create function private.propose_plan_time(plan_id uuid, new_start timestamptz, new_end timestamptz)
returns setof public.plan_proposals
language plpgsql security definer set search_path = '' as $$
declare
    caller uuid := auth.uid();
    p public.plan_proposals;
    other_person uuid;
    connection uuid;
begin
    if caller is null then raise insufficient_privilege; end if;
    select * into p from public.plan_proposals where id = plan_id and caller in (sender_id, recipient_id);
    if not found then raise insufficient_privilege; end if;
    select id into connection from public.person_connections
    where person_a = least(p.sender_id, p.recipient_id) and person_b = greatest(p.sender_id, p.recipient_id)
    for key share;
    if not found then raise exception 'The connection has ended' using errcode = 'FM007'; end if;

    select * into p from public.plan_proposals where id = plan_id and caller in (sender_id, recipient_id) for update;
    if not found then raise insufficient_privilege; end if;
    if p.status not in ('pending', 'accepted') or p.starts_at <= now()
       or (p.status = 'pending' and caller <> p.recipient_id)
       or (p.status = 'accepted' and caller = p.change_by)
       or new_start is null or new_end is null or new_start <= now()
       or new_start > now() + interval '31 days' or new_end <= new_start
       or new_end - new_start > interval '12 hours'
       or (new_start = p.starts_at and new_end = p.ends_at) then
        raise exception 'Invalid alternative plan time' using errcode = 'FM004';
    end if;
    if p.status = 'accepted' and not p.schedule_links_ready then
        raise exception 'Legacy plan activities could not be linked safely' using errcode = 'FM008';
    end if;

    other_person := case when caller = p.sender_id then p.recipient_id else p.sender_id end;
    if p.status = 'pending' then
        if (select count(*) from public.plan_proposals where sender_id = caller
            and status = 'pending' and starts_at > now()) >= 20 then
            raise exception 'Pending plan limit reached' using errcode = 'FM001';
        end if;
        update public.plan_proposals set sender_id = caller, recipient_id = other_person,
            starts_at = new_start, ends_at = new_end
        where id = plan_id returning * into p;
    else
        update public.plan_proposals set change_by = caller, change_starts_at = new_start, change_ends_at = new_end
        where id = plan_id returning * into p;
    end if;
    if not exists (select 1 from public.connection_preferences pref
                   where pref.connection_id = connection and pref.owner_id = other_person and pref.muted) then
        perform private.queue_push('plan', array[other_person], jsonb_build_object(
            'id', p.id, 'user_id', caller, 'title', p.title, 'starts_at', new_start, 'ends_at', new_end,
            'name', (select display_name from public.account_profiles where id = caller)));
    end if;
    return next p;
end;
$$;

create function private.answer_plan_time(plan_id uuid, accept boolean, expected_start timestamptz, expected_end timestamptz)
returns setof public.plan_proposals
language plpgsql security definer set search_path = '' as $$
declare
    caller uuid := auth.uid();
    p public.plan_proposals;
    person uuid;
    activity_id uuid;
    zone text;
    local_start timestamp;
    local_end timestamp;
begin
    if caller is null or accept is null then raise insufficient_privilege; end if;
    select * into p from public.plan_proposals where id = plan_id and caller in (sender_id, recipient_id);
    if not found then raise insufficient_privilege; end if;
    perform 1 from public.person_connections
    where person_a = least(p.sender_id, p.recipient_id) and person_b = greatest(p.sender_id, p.recipient_id)
    for key share;
    if not found then raise exception 'The connection has ended' using errcode = 'FM007'; end if;
    select * into p from public.plan_proposals where id = plan_id and caller in (sender_id, recipient_id) for update;
    if not found then raise insufficient_privilege; end if;
    if p.status <> 'accepted' or p.change_by is null or p.change_by = caller or p.starts_at <= now()
       or p.change_starts_at <= now() or p.change_starts_at is distinct from expected_start
       or p.change_ends_at is distinct from expected_end then
        raise exception 'The alternative plan time is no longer pending' using errcode = 'FM004';
    end if;
    perform private.queue_push('plan_answer', array[p.change_by], jsonb_build_object(
        'id', p.id, 'user_id', caller, 'title', p.title, 'starts_at', p.change_starts_at, 'accepted', accept,
        'name', (select display_name from public.account_profiles where id = caller)));
    if accept then
        foreach person in array array[least(p.sender_id, p.recipient_id), greatest(p.sender_id, p.recipient_id)] loop
            activity_id := coalesce(case when person = p.sender_id then p.sender_schedule_id else p.recipient_schedule_id end,
                gen_random_uuid());
            select timezone into zone from public.account_profiles where id = person;
            local_start := p.change_starts_at at time zone zone;
            local_end := p.change_ends_at at time zone zone;
            begin
                insert into public.personal_schedule(id, user_id, day_of_week, start_time, end_time, title, location,
                    category, modality, ends_next_day, one_off_date)
                values (activity_id, person, extract(isodow from local_start)::int, local_start::time, local_end::time,
                    p.title, p.location, 'free', 'presencial', local_end::date > local_start::date, local_start::date)
                on conflict (id) do update set day_of_week = excluded.day_of_week, start_time = excluded.start_time,
                    end_time = excluded.end_time, ends_next_day = excluded.ends_next_day, one_off_date = excluded.one_off_date
                where public.personal_schedule.user_id = person;
                if not found then raise insufficient_privilege; end if;
                if person = p.sender_id then p.sender_schedule_id := activity_id;
                else p.recipient_schedule_id := activity_id; end if;
            exception when exclusion_violation then
                if person <> caller then
                    raise exception 'The plan clashes with the other schedule' using errcode = 'FM005';
                end if;
                raise;
            end;
        end loop;
    end if;
    return query update public.plan_proposals set change_by = null, change_starts_at = null, change_ends_at = null,
        starts_at = case when accept then p.change_starts_at else p.starts_at end,
        ends_at = case when accept then p.change_ends_at else p.ends_at end,
        sender_schedule_id = p.sender_schedule_id, recipient_schedule_id = p.recipient_schedule_id
    where id = plan_id returning *;
end;
$$;

create function public.propose_plan_time(plan_id uuid, new_start timestamptz, new_end timestamptz)
returns setof public.plan_proposals language sql security invoker set search_path = '' as $$
    select * from private.propose_plan_time(plan_id, new_start, new_end);
$$;
create function public.answer_plan_time(plan_id uuid, accept boolean, expected_start timestamptz, expected_end timestamptz)
returns setof public.plan_proposals language sql security invoker set search_path = '' as $$
    select * from private.answer_plan_time(plan_id, accept, expected_start, expected_end);
$$;

revoke all on function private.propose_plan_time(uuid, timestamptz, timestamptz),
    public.propose_plan_time(uuid, timestamptz, timestamptz),
    private.answer_plan_time(uuid, boolean, timestamptz, timestamptz),
    public.answer_plan_time(uuid, boolean, timestamptz, timestamptz) from public, anon;
grant execute on function private.propose_plan_time(uuid, timestamptz, timestamptz),
    public.propose_plan_time(uuid, timestamptz, timestamptz),
    private.answer_plan_time(uuid, boolean, timestamptz, timestamptz),
    public.answer_plan_time(uuid, boolean, timestamptz, timestamptz) to authenticated;

commit;
