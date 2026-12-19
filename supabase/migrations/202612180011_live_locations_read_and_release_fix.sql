-- KveliDelivery: map readers are enrolled devices, not necessarily active drivers.
-- Publishing GPS still requires a valid per-driver lease (upsert_driver_location).
-- Releasing/finishing one driver removes only that driver's last GPS point.
begin;

create or replace function public.pull_driver_locations(
    p_group_id uuid,
    p_device_id text,
    p_lease_token_hash text
)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
begin
    perform public.expire_driver_leases(p_group_id);

    -- The Edge Function authenticates the device token before calling this RPC.
    -- Keep this database-side membership check as defense in depth.
    if not exists (
        select 1
          from public.devices d
         where d.group_id = p_group_id
           and d.device_id = p_device_id
           and d.active = true
    ) then
        raise exception 'Устройство не авторизовано';
    end if;

    -- p_lease_token_hash remains in the signature for PostgREST compatibility,
    -- but is intentionally not required for read-only map access.
    return coalesce((
        select jsonb_agg(jsonb_build_object(
            'device_id', l.device_id,
            'driver_number', l.driver_number,
            'display_name', d.display_name,
            'latitude', l.latitude,
            'longitude', l.longitude,
            'accuracy_m', l.accuracy_m,
            'bearing', l.bearing,
            'speed_mps', l.speed_mps,
            'recorded_at', l.recorded_at
        ) order by l.driver_number)
          from public.driver_locations l
          join public.devices d
            on d.group_id = l.group_id
           and d.device_id = l.device_id
           and d.active = true
          join public.driver_leases lease
            on lease.group_id = l.group_id
           and lease.device_id = l.device_id
           and lease.driver_number = l.driver_number
           and lease.active = true
           and lease.lease_until > now()
           and lease.shift_day = public.group_business_day(p_group_id)
         where l.group_id = p_group_id
           and l.recorded_at > now() - interval '3 minutes'
    ), '[]'::jsonb);
end;
$$;

create or replace function public.release_device_driver_leases(
    p_group_id uuid,
    p_device_id text
)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
declare
    v_updated integer;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));

    if not exists (
        select 1
          from public.devices d
         where d.group_id = p_group_id
           and d.device_id = p_device_id
           and d.active = true
    ) then
        raise exception 'Устройство не авторизовано';
    end if;

    update public.driver_leases
       set active = false,
           lease_token_hash = null,
           lease_until = null
     where group_id = p_group_id
       and device_id = p_device_id
       and active = true;
    get diagnostics v_updated = row_count;

    -- Also remove any last-known position owned by this device. This remains safe
    -- when the old Android lease token was lost by an earlier application version.
    delete from public.driver_locations
     where group_id = p_group_id
       and device_id = p_device_id;

    return v_updated > 0;
end;
$$;

create or replace function public.release_driver(
    p_group_id uuid,
    p_driver_number smallint,
    p_device_id text,
    p_lease_token_hash text
)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
declare
    v_updated integer;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    update public.driver_leases
       set active = false,
           lease_token_hash = null,
           lease_until = null
     where group_id = p_group_id
       and driver_number = p_driver_number
       and device_id = p_device_id
       and lease_token_hash = p_lease_token_hash
       and active = true;
    get diagnostics v_updated = row_count;

    if v_updated > 0 then
        delete from public.driver_locations
         where group_id = p_group_id
           and device_id = p_device_id
           and driver_number = p_driver_number;
    end if;
    return v_updated > 0;
end;
$$;

create or replace function public.finish_driver_trip(
    p_group_id uuid,
    p_driver_number smallint,
    p_device_id text,
    p_lease_token_hash text
)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
declare
    v_updated integer;
    v_day date;
    v_finish_count integer;
    v_shared_enabled boolean := true;
    v_reset_at bigint;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    v_day := public.group_business_day(p_group_id);

    update public.driver_leases
       set active = false, lease_token_hash = null, lease_until = null
     where group_id = p_group_id
       and driver_number = p_driver_number
       and device_id = p_device_id
       and lease_token_hash = p_lease_token_hash
       and active = true
       and lease_until > now()
       and shift_day = v_day;
    get diagnostics v_updated = row_count;

    if v_updated > 0 then
        -- A driver's point disappears immediately when that driver finishes,
        -- even while the other members of the team continue their runs.
        delete from public.driver_locations
         where group_id = p_group_id
           and device_id = p_device_id
           and driver_number = p_driver_number;

        delete from public.shared_documents
         where group_id = p_group_id and document_key = 'trip:' || p_driver_number::text;

        select shared_board_enabled into v_shared_enabled
          from public.group_settings where group_id = p_group_id;
        v_shared_enabled := coalesce(v_shared_enabled, true);

        if v_shared_enabled then
            insert into public.delivery_board_finishes(group_id, business_day, driver_number, finished_at)
            values (p_group_id, v_day, p_driver_number, now())
            on conflict (group_id, business_day, driver_number)
            do update set finished_at = excluded.finished_at;

            select count(*) into v_finish_count
              from public.delivery_board_finishes
             where group_id = p_group_id and business_day = v_day;

            if v_finish_count >= 3 then
                v_reset_at := (extract(epoch from clock_timestamp()) * 1000)::bigint;
                insert into public.shared_documents(group_id, document_key, payload, revision, updated_at, updated_by)
                values (
                    p_group_id,
                    'delivery_board',
                    jsonb_build_object(
                        'active', true,
                        'businessDay', v_day::text,
                        'people', '[]'::jsonb,
                        'tombstones', '[]'::jsonb,
                        'slotMode', 'AUTO',
                        'slotModeUpdatedAt', v_reset_at,
                        'updatedAt', v_reset_at,
                        'adminClearAt', v_reset_at,
                        'resetReason', 'all_drivers_finished'
                    ),
                    1,
                    now(),
                    'system:all-drivers-finished'
                )
                on conflict (group_id, document_key) do update
                   set payload = excluded.payload,
                       revision = public.shared_documents.revision + 1,
                       updated_at = now(),
                       updated_by = 'system:all-drivers-finished';

                delete from public.delivery_list_heads
                 where group_id = p_group_id and business_day = v_day;
                delete from public.delivery_list_submissions
                 where group_id = p_group_id and business_day = v_day;
                delete from public.delivery_board_finishes
                 where group_id = p_group_id and business_day = v_day;
                delete from public.driver_locations where group_id = p_group_id;
            end if;
        end if;
    end if;
    return v_updated > 0;
end;
$$;

revoke all on function public.pull_driver_locations(uuid, text, text) from public, anon, authenticated;
revoke all on function public.release_driver(uuid, smallint, text, text) from public, anon, authenticated;
revoke all on function public.release_device_driver_leases(uuid, text) from public, anon, authenticated;
revoke all on function public.finish_driver_trip(uuid, smallint, text, text) from public, anon, authenticated;
grant execute on function public.pull_driver_locations(uuid, text, text) to service_role;
grant execute on function public.release_driver(uuid, smallint, text, text) to service_role;
grant execute on function public.release_device_driver_leases(uuid, text) to service_role;
grant execute on function public.finish_driver_trip(uuid, smallint, text, text) to service_role;

notify pgrst, 'reload schema';
commit;
