-- Import a mixed batch as a single transaction under the caller's existing RLS and column grants.
create function public.import_personal_schedule(activities jsonb)
returns setof public.personal_schedule
language plpgsql security invoker set search_path = '' as $$
declare
    owner_id uuid := auth.uid();
    item record;
    exception_key text;
    imported_id uuid;
    imported_ids uuid[] := '{}';
begin
    if owner_id is null then raise insufficient_privilege; end if;
    if jsonb_typeof(activities) is distinct from 'array' then
        raise invalid_parameter_value;
    end if;
    if jsonb_array_length(activities) not between 1 and 200 then
        raise invalid_parameter_value;
    end if;

    for item in select * from jsonb_to_recordset(activities) as row_data(
        id uuid, day_of_week integer, start_time time, end_time time, title text,
        location text, category text, modality text, ends_next_day boolean,
        one_off_date date, occurrence_exceptions jsonb
    ) loop
        if item.id is null or item.id = any(imported_ids) then raise invalid_parameter_value; end if;

        insert into public.personal_schedule as target (
            id, user_id, day_of_week, start_time, end_time, title, location,
            category, modality, ends_next_day, one_off_date
        ) values (
            item.id, owner_id, item.day_of_week, item.start_time, item.end_time, item.title,
            item.location, coalesce(item.category, 'university'), coalesce(item.modality, 'presencial'),
            coalesce(item.ends_next_day, false), item.one_off_date
        )
        on conflict (id) do update set
            day_of_week = excluded.day_of_week, start_time = excluded.start_time, end_time = excluded.end_time,
            title = excluded.title, location = excluded.location, category = excluded.category,
            modality = excluded.modality, ends_next_day = excluded.ends_next_day, one_off_date = excluded.one_off_date
        where target.user_id = owner_id
        returning target.id into imported_id;

        if not found then raise insufficient_privilege; end if;
        imported_ids := array_append(imported_ids, imported_id);
        if item.occurrence_exceptions is not null then
            if item.one_off_date is not null or jsonb_typeof(item.occurrence_exceptions) <> 'object' then
                raise invalid_parameter_value;
            end if;
            for exception_key in select jsonb_object_keys(item.occurrence_exceptions) loop
                perform public.change_schedule_occurrence(imported_id, exception_key::date, 'cancel');
            end loop;
        end if;
    end loop;

    return query select s.* from public.personal_schedule s
        where s.user_id = owner_id and s.id = any(imported_ids);
end;
$$;

revoke all on function public.import_personal_schedule(jsonb) from public, anon;
grant execute on function public.import_personal_schedule(jsonb) to authenticated;
