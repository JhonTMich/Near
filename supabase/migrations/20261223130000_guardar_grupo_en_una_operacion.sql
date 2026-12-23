-- Saving a group took three requests from the app (the group, the members removed and the members
-- added), so a failure in the middle left it half saved. This does all of it in one transaction and
-- under the caller's own permissions: the row-level policies and the limits still decide.
begin;
set local lock_timeout = '5s';

create function public.save_person_group(group_id uuid, group_name text, member_ids uuid[])
returns public.person_groups
language plpgsql security invoker set search_path = '' as $$
declare saved public.person_groups;
begin
    if group_id is null then
        insert into public.person_groups(name) values (trim(group_name)) returning * into saved;
    else
        update public.person_groups g set name = trim(group_name)
        where g.id = save_person_group.group_id and g.owner_id = (select auth.uid())
        returning * into saved;
        if saved.id is null then
            raise exception 'Group not found' using errcode = '42501';
        end if;
    end if;
    delete from public.person_group_members m
    where m.group_id = saved.id and not (m.member_id = any(coalesce(member_ids, '{}')));
    insert into public.person_group_members(group_id, member_id)
    select saved.id, wanted from unnest(coalesce(member_ids, '{}')) wanted
    where not exists (select 1 from public.person_group_members m where m.group_id = saved.id and m.member_id = wanted);
    return saved;
end;
$$;
revoke all on function public.save_person_group(uuid, text, uuid[]) from public, anon;
grant execute on function public.save_person_group(uuid, text, uuid[]) to authenticated;
commit;
