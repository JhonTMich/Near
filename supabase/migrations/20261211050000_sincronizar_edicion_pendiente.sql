begin;
set local lock_timeout = '5s';

-- Compare the fields the editor owns under the same lock as all personal schedule writes.
create function private.editable_schedule_fields(s public.personal_schedule)
returns jsonb language sql immutable security invoker set search_path = '' as $$
    select jsonb_build_array(s.day_of_week, s.start_time, s.end_time, s.title, s.location,
        s.category, s.modality, s.ends_next_day, s.one_off_date, coalesce(s.travel_minutes, 0));
$$;
revoke all on function private.editable_schedule_fields(public.personal_schedule) from public, anon;
grant execute on function private.editable_schedule_fields(public.personal_schedule) to authenticated;

create function public.apply_pending_schedule_edit(account_id uuid, rows jsonb, baseline jsonb)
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
                travel_minutes = coalesce(item.travel_minutes, 0)
            where id = item.id and user_id = account_id;
        elsif raw_previous is not null then
            raise exception 'Schedule changed while offline' using errcode = 'FM009';
        else
            insert into public.personal_schedule(id, user_id, day_of_week, start_time, end_time,
                title, location, category, modality, ends_next_day, one_off_date, travel_minutes)
            values (item.id, account_id, item.day_of_week, item.start_time, item.end_time,
                item.title, item.location, item.category, item.modality, item.ends_next_day,
                item.one_off_date, coalesce(item.travel_minutes, 0));
        end if;
    end loop;
end;
$$;
revoke all on function public.apply_pending_schedule_edit(uuid, jsonb, jsonb) from public, anon;
grant execute on function public.apply_pending_schedule_edit(uuid, jsonb, jsonb) to authenticated;
commit;
