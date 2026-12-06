-- Import a mixed batch as a single transaction under the caller's existing RLS and column grants.
create function public.import_personal_schedule(activities jsonb)
returns setof public.personal_schedule
language plpgsql security invoker set search_path = '' as $$
declare
    owner_id uuid := auth.uid();
    item record;
    exception_key text;
    exception_data jsonb;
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

    perform pg_advisory_xact_lock(hashtext('findme:schedule:' || owner_id::text));

    for item in select * from jsonb_to_recordset(activities) as row_data(
        id uuid, day_of_week integer, start_time time, end_time time, title text,
        location text, category text, modality text, ends_next_day boolean,
        one_off_date date, occurrence_exceptions jsonb
    ) loop
        if item.id is null or item.id = any(imported_ids) then raise invalid_parameter_value; end if;

        -- An update must still work when the account is at its insert limit.
        update public.personal_schedule as target set
            day_of_week = item.day_of_week, start_time = item.start_time, end_time = item.end_time,
            title = item.title, location = item.location, category = coalesce(item.category, 'university'),
            modality = coalesce(item.modality, 'presencial'), ends_next_day = coalesce(item.ends_next_day, false),
            one_off_date = item.one_off_date
        where target.id = item.id and target.user_id = owner_id
        returning target.id into imported_id;

        if not found then
            insert into public.personal_schedule (
                id, user_id, day_of_week, start_time, end_time, title, location,
                category, modality, ends_next_day, one_off_date
            ) values (
                item.id, owner_id, item.day_of_week, item.start_time, item.end_time, item.title,
                item.location, coalesce(item.category, 'university'), coalesce(item.modality, 'presencial'),
                coalesce(item.ends_next_day, false), item.one_off_date
            ) returning id into imported_id;
        end if;
        imported_ids := array_append(imported_ids, imported_id);
        if item.occurrence_exceptions is not null then
            if item.one_off_date is not null or jsonb_typeof(item.occurrence_exceptions) <> 'object' then
                raise invalid_parameter_value;
            end if;
            for exception_key, exception_data in select key, value from jsonb_each(item.occurrence_exceptions) loop
                if (exception_data->>'cancelled')::boolean is true then
                    perform public.change_schedule_occurrence(imported_id, exception_key::date, 'cancel');
                else
                    perform public.change_schedule_occurrence(imported_id, exception_key::date, 'move',
                        (exception_data->>'date')::date, (exception_data->>'start_time')::time,
                        (exception_data->>'end_time')::time, coalesce((exception_data->>'ends_next_day')::boolean, false));
                end if;
            end loop;
        end if;
    end loop;

    return query select s.* from public.personal_schedule s
        where s.user_id = owner_id and s.id = any(imported_ids);
end;
$$;

revoke all on function public.import_personal_schedule(jsonb) from public, anon;
grant execute on function public.import_personal_schedule(jsonb) to authenticated;
