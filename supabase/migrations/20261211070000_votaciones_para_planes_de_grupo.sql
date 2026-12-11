begin;
set local lock_timeout = '5s';

create table public.group_plan_polls (
    id uuid primary key,
    group_id uuid not null references public.person_groups(id) on delete cascade,
    owner_id uuid not null references public.account_profiles(id) on delete cascade,
    title text not null check (length(trim(title)) between 1 and 120),
    starts timestamptz[] not null check (cardinality(starts) between 2 and 3),
    duration integer not null check (duration in (30, 60, 90, 120))
);
create index group_plan_polls_owner on public.group_plan_polls(owner_id);
create table public.group_plan_poll_members (
    poll_id uuid not null references public.group_plan_polls(id) on delete cascade,
    person_id uuid not null references public.account_profiles(id) on delete cascade,
    choices integer[] not null default '{}',
    primary key (poll_id, person_id)
);
create index group_plan_poll_members_person on public.group_plan_poll_members(person_id);
alter table public.group_plan_polls enable row level security;
alter table public.group_plan_poll_members enable row level security;
revoke all on public.group_plan_polls, public.group_plan_poll_members from anon, authenticated;

create function private.remove_group_poll_voter() returns trigger
language plpgsql security definer set search_path = '' as $$
begin
    delete from public.group_plan_poll_members m using public.group_plan_polls p
    where p.id = m.poll_id and p.group_id = old.group_id and m.person_id = old.member_id;
    return null;
end;
$$;
revoke all on function private.remove_group_poll_voter() from public, anon, authenticated;
create trigger remove_group_poll_voter after delete on public.person_group_members
    for each row execute function private.remove_group_poll_voter();

create function public.group_plan_polls_for_me() returns setof jsonb
language sql stable security definer set search_path = '' as $$
    select jsonb_build_object(
        'id', p.id, 'owner_id', p.owner_id, 'owner_name', profile.display_name, 'title', p.title,
        'options', (select jsonb_agg(jsonb_build_object(
            'number', opt.ordinality, 'starts_at', opt.start_at,
            'ends_at', opt.start_at + make_interval(mins => p.duration),
            'votes', (select count(*) from public.group_plan_poll_members m
                left join public.person_group_members g on g.group_id = p.group_id and g.member_id = m.person_id
                where m.poll_id = p.id and opt.ordinality::integer = any(m.choices)
                  and (m.person_id = p.owner_id or g.member_id is not null)),
            'selected', opt.ordinality::integer = any(mine.choices)) order by opt.ordinality)
            from unnest(p.starts) with ordinality opt(start_at, ordinality)
            where opt.start_at > now())
    )
    from public.group_plan_polls p
    join public.account_profiles profile on profile.id = p.owner_id
    join public.group_plan_poll_members mine on mine.poll_id = p.id and mine.person_id = auth.uid()
    where p.starts[cardinality(p.starts)] > now()
      and (p.owner_id = auth.uid() or exists (select 1 from public.person_group_members g
               where g.group_id = p.group_id and g.member_id = auth.uid()))
    order by p.starts[1], p.id;
$$;

create function public.create_group_plan_poll(poll_id uuid, group_id uuid, title text, options timestamptz[], duration integer)
returns void language plpgsql security definer set search_path = '' as $$
declare
    owner uuid := auth.uid();
    sorted timestamptz[];
begin
    if owner is null then raise insufficient_privilege; end if;
    perform 1 from public.person_groups g where g.id = create_group_plan_poll.group_id and g.owner_id = owner for update;
    if not found then raise insufficient_privilege; end if;
    if exists (select 1 from public.group_plan_polls p where p.id = poll_id and p.group_id = create_group_plan_poll.group_id
        and p.owner_id = owner) then return; end if;
    select array_agg(distinct option order by option) into sorted from unnest(options) option;
    if poll_id is null or title is null or length(trim(title)) not between 1 and 120
       or cardinality(options) is null or cardinality(options) not between 2 and 3
       or array_position(options, null) is not null or cardinality(sorted) <> cardinality(options)
       or sorted[1] <= now() or sorted[cardinality(sorted)] > now() + interval '31 days'
       or duration is null or duration not in (30, 60, 90, 120) then
        raise exception 'Invalid group plan options' using errcode = 'FM004';
    end if;
    delete from public.group_plan_polls p where p.group_id = create_group_plan_poll.group_id
        and p.starts[cardinality(p.starts)] < now() - interval '7 days';
    if (select count(*) from public.group_plan_polls p
        where p.group_id = create_group_plan_poll.group_id and p.starts[cardinality(p.starts)] > now()) >= 10 then
        raise exception 'Group poll limit reached' using errcode = 'FM001';
    end if;
    insert into public.group_plan_polls(id, group_id, owner_id, title, starts, duration)
    values (poll_id, group_id, owner, trim(title), sorted, duration);
    insert into public.group_plan_poll_members(poll_id, person_id)
    select poll_id, g.member_id from public.person_group_members g where g.group_id = create_group_plan_poll.group_id;
    if not found then raise exception 'The group has no members' using errcode = 'FM004'; end if;
    insert into public.group_plan_poll_members(poll_id, person_id) values(poll_id, owner);
end;
$$;

create function public.vote_group_plan_poll(poll_id uuid, option_number integer, can_attend boolean)
returns void language plpgsql security definer set search_path = '' as $$
declare
    caller uuid := auth.uid();
    p public.group_plan_polls;
begin
    if caller is null then raise insufficient_privilege; end if;
    select * into p from public.group_plan_polls where id = vote_group_plan_poll.poll_id for update;
    if not found or (p.owner_id <> caller and not exists (select 1 from public.person_group_members g
        where g.group_id = p.group_id and g.member_id = caller)) then raise insufficient_privilege; end if;
    if option_number is null or can_attend is null or option_number not between 1 and cardinality(p.starts)
       or p.starts[option_number] <= now() then
        raise exception 'Invalid or expired option' using errcode = 'FM004';
    end if;
    update public.group_plan_poll_members m set choices = case
        when can_attend and option_number = any(m.choices) then m.choices
        when can_attend then array_append(m.choices, option_number)
        else array_remove(m.choices, option_number) end
    where m.poll_id = p.id and m.person_id = caller;
    if not found then raise insufficient_privilege; end if;
end;
$$;

create function public.delete_group_plan_poll(poll_id uuid)
returns void language sql security definer set search_path = '' as $$
    delete from public.group_plan_polls where id = poll_id and owner_id = auth.uid();
$$;

revoke all on function public.group_plan_polls_for_me(), public.create_group_plan_poll(uuid, uuid, text, timestamptz[], integer),
    public.vote_group_plan_poll(uuid, integer, boolean), public.delete_group_plan_poll(uuid) from public, anon;
grant execute on function public.group_plan_polls_for_me(), public.create_group_plan_poll(uuid, uuid, text, timestamptz[], integer),
    public.vote_group_plan_poll(uuid, integer, boolean), public.delete_group_plan_poll(uuid) to authenticated;
commit;
