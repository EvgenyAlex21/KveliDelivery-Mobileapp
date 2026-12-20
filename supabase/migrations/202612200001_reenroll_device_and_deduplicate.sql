create or replace function public.register_device_with_code(
    p_group_id uuid,
    p_device_id text,
    p_display_name text,
    p_device_model text,
    p_token_hash text,
    p_code_hash text,
    p_is_bootstrap boolean
)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
declare
    v_existing public.devices%rowtype;
    v_has_existing boolean;
    v_consumed integer := 0;
    v_written integer := 0;
    v_duplicate_device_id text;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    select * into v_existing
      from public.devices
     where device_id = p_device_id
     for update;
    v_has_existing := found;

    if v_has_existing and v_existing.group_id <> p_group_id then
        return false;
    end if;

    if v_has_existing and v_existing.active and v_existing.token_hash = p_token_hash then
        update public.devices
           set last_seen_at = now(),
               display_name = p_display_name,
               device_model = p_device_model
         where device_id = p_device_id;
        return true;
    end if;

    if p_is_bootstrap then
        insert into public.bootstrap_pairings(group_id, code_hash)
        values (p_group_id, p_code_hash)
        on conflict (group_id) do nothing;
        update public.bootstrap_pairings
           set used_at = now(), used_by_device_id = p_device_id
         where group_id = p_group_id
           and code_hash = p_code_hash
           and used_at is null;
        get diagnostics v_consumed = row_count;
    else
        update public.enrollment_codes
           set used_at = now(), used_by_device_id = p_device_id
         where group_id = p_group_id
           and code_hash = p_code_hash
           and used_at is null
           and expires_at > now();
        get diagnostics v_consumed = row_count;
    end if;

    if v_consumed <> 1 then
        return false;
    end if;

    for v_duplicate_device_id in
        select device_id
          from public.devices
         where group_id = p_group_id
           and device_id <> p_device_id
           and lower(trim(display_name)) = lower(trim(p_display_name))
           and lower(regexp_replace(trim(device_model), '\s+', ' ', 'g')) =
               lower(regexp_replace(trim(p_device_model), '\s+', ' ', 'g'))
    loop
        update public.driver_leases
           set active = false,
               device_id = null,
               lease_token_hash = null,
               lease_until = null,
               shift_day = null,
               claimed_at = null,
               last_heartbeat_at = now()
         where group_id = p_group_id
           and device_id = v_duplicate_device_id;

        delete from public.driver_location_sharing
         where group_id = p_group_id
           and device_id = v_duplicate_device_id;
        delete from public.driver_locations
         where group_id = p_group_id
           and device_id = v_duplicate_device_id;

        update public.enrollment_codes
           set used_by_device_id = null
         where group_id = p_group_id
           and used_by_device_id = v_duplicate_device_id;
        update public.bootstrap_pairings
           set used_by_device_id = null
         where group_id = p_group_id
           and used_by_device_id = v_duplicate_device_id;

        delete from public.devices
         where group_id = p_group_id
           and device_id = v_duplicate_device_id;
    end loop;


    if v_has_existing then
        update public.driver_leases
           set active = false,
               device_id = null,
               lease_token_hash = null,
               lease_until = null,
               shift_day = null,
               claimed_at = null,
               last_heartbeat_at = now()
         where group_id = p_group_id
           and device_id = p_device_id;

        delete from public.driver_location_sharing
         where group_id = p_group_id
           and device_id = p_device_id;
        delete from public.driver_locations
         where group_id = p_group_id
           and device_id = p_device_id;

        update public.devices
           set display_name = p_display_name,
               device_model = p_device_model,
               token_hash = p_token_hash,
               active = true,
               last_seen_at = now(),
               disabled_at = null
         where device_id = p_device_id
           and group_id = p_group_id;
        get diagnostics v_written = row_count;
        return v_written = 1;
    end if;


    insert into public.devices (
        device_id,
        group_id,
        display_name,
        device_model,
        token_hash,
        active,
        created_at,
        last_seen_at,
        disabled_at
    ) values (
        p_device_id,
        p_group_id,
        p_display_name,
        p_device_model,
        p_token_hash,
        true,
        now(),
        now(),
        null
    )
    on conflict (device_id) do update set
        group_id = excluded.group_id,
        display_name = excluded.display_name,
        device_model = excluded.device_model,
        token_hash = excluded.token_hash,
        active = true,
        last_seen_at = now(),
        disabled_at = null
    where public.devices.active = false
      and public.devices.group_id = excluded.group_id;

    get diagnostics v_written = row_count;
    return v_written = 1;
end;
$$;

revoke all on function public.register_device_with_code(uuid, text, text, text, text, text, boolean) from public, anon, authenticated;
grant execute on function public.register_device_with_code(uuid, text, text, text, text, text, boolean) to service_role;
notify pgrst, 'reload schema';
