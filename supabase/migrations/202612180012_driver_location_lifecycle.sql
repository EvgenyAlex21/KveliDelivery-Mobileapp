-- Kveli Delivery: GPS is enabled only while a shared processed delivery list is open.
-- Finishing/releasing a session, leaving the Result screen, admin force-release,
-- reset-all, device disable, and 07:00 maintenance remove both the point and its
-- server-side permission to publish another point.
begin;

create table if not exists public.driver_location_sharing (
    group_id uuid not null references public.driver_groups(id) on delete cascade,
    device_id text not null,
    driver_number smallint not null check (driver_number between 1 and 3),
    lease_token_hash text not null,
    shift_day date not null,
    enabled boolean not null default true,
    updated_at timestamptz not null default now(),
    primary key (group_id, device_id)
);

alter table public.driver_location_sharing enable row level security;
revoke all on public.driver_location_sharing from public, anon, authenticated;

-- Enabling requires the exact active driver lease. Disabling only requires the
-- authenticated device and removes its own point; no other driver's data is touched.
create or replace function public.set_driver_location_sharing(
    p_group_id uuid,
    p_device_id text,
    p_driver_number smallint,
    p_lease_token_hash text,
    p_enabled boolean
)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
declare
    v_day date;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text || ':' || p_device_id));

    if not exists (
        select 1 from public.devices
         where group_id = p_group_id and device_id = p_device_id and active = true
    ) then
        raise exception 'Устройство не авторизовано';
    end if;

    if coalesce(p_enabled, false) then
        v_day := public.group_business_day(p_group_id);
        if p_driver_number not between 1 and 3 or coalesce(length(p_lease_token_hash), 0) < 32 then
            raise exception 'Некорректная водительская сессия для геолокации';
        end if;
        if not exists (
            select 1 from public.driver_leases
             where group_id = p_group_id
               and device_id = p_device_id
               and driver_number = p_driver_number
               and lease_token_hash = p_lease_token_hash
               and active = true
               and lease_until > now()
               and shift_day = v_day
        ) then
            raise exception 'Нет действующего водительского места';
        end if;

        insert into public.driver_location_sharing(
            group_id, device_id, driver_number, lease_token_hash, shift_day, enabled, updated_at
        ) values (
            p_group_id, p_device_id, p_driver_number, p_lease_token_hash, v_day, true, now()
        )
        on conflict (group_id, device_id) do update set
            driver_number = excluded.driver_number,
            lease_token_hash = excluded.lease_token_hash,
            shift_day = excluded.shift_day,
            enabled = true,
            updated_at = now();
        return true;
    end if;

    delete from public.driver_location_sharing
     where group_id = p_group_id and device_id = p_device_id;
    delete from public.driver_locations
     where group_id = p_group_id and device_id = p_device_id;
    return true;
end;
$$;

-- Coordinate upload is rejected unless the client explicitly enabled sharing for
-- the current Result screen. The per-device advisory lock serializes stop vs upload.
create or replace function public.upsert_driver_location(
    p_group_id uuid,
    p_device_id text,
    p_lease_token_hash text,
    p_driver_number smallint,
    p_latitude double precision,
    p_longitude double precision,
    p_accuracy_m double precision,
    p_bearing double precision,
    p_speed_mps double precision
)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
declare
    v_day date;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text || ':' || p_device_id));
    v_day := public.group_business_day(p_group_id);

    if p_latitude is null or p_longitude is null
       or p_latitude not between -90 and 90
       or p_longitude not between -180 and 180 then
        raise exception 'Некорректные координаты';
    end if;
    if not exists (
        select 1 from public.devices
         where group_id = p_group_id and device_id = p_device_id and active = true
    ) then
        raise exception 'Устройство не авторизовано';
    end if;
    if not exists (
        select 1 from public.driver_leases
         where group_id = p_group_id
           and device_id = p_device_id
           and driver_number = p_driver_number
           and lease_token_hash = p_lease_token_hash
           and active = true
           and lease_until > now()
           and shift_day = v_day
    ) then
        raise exception 'Нет активной водительской смены';
    end if;
    if not exists (
        select 1 from public.driver_location_sharing
         where group_id = p_group_id
           and device_id = p_device_id
           and driver_number = p_driver_number
           and lease_token_hash = p_lease_token_hash
           and shift_day = v_day
           and enabled = true
    ) then
        raise exception 'Передача геопозиции выключена для текущего экрана';
    end if;

    insert into public.driver_locations(
        group_id, device_id, driver_number, latitude, longitude,
        accuracy_m, bearing, speed_mps, recorded_at
    ) values (
        p_group_id, p_device_id, p_driver_number, p_latitude, p_longitude,
        p_accuracy_m, p_bearing, p_speed_mps, now()
    )
    on conflict (group_id, device_id) do update set
        driver_number = excluded.driver_number,
        latitude = excluded.latitude,
        longitude = excluded.longitude,
        accuracy_m = excluded.accuracy_m,
        bearing = excluded.bearing,
        speed_mps = excluded.speed_mps,
        recorded_at = now();
    return true;
end;
$$;

-- Explicit stop action for an enrolled device. It is safe after the lease has
-- already been removed by finish/admin, and it can only clear this device's point.
create or replace function public.clear_own_driver_location(
    p_group_id uuid,
    p_device_id text
)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text || ':' || p_device_id));
    if not exists (
        select 1 from public.devices
         where group_id = p_group_id and device_id = p_device_id and active = true
    ) then
        raise exception 'Устройство не авторизовано';
    end if;
    delete from public.driver_location_sharing
     where group_id = p_group_id and device_id = p_device_id;
    delete from public.driver_locations
     where group_id = p_group_id and device_id = p_device_id;
    return true;
end;
$$;

-- Release removes the GPS point and the permission to publish it.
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
    perform pg_advisory_xact_lock(hashtext(p_group_id::text || ':' || p_device_id));
    update public.driver_leases
       set active = false, lease_token_hash = null, lease_until = null
     where group_id = p_group_id and driver_number = p_driver_number
       and device_id = p_device_id and lease_token_hash = p_lease_token_hash
       and active = true;
    get diagnostics v_updated = row_count;
    if v_updated > 0 then
        delete from public.driver_location_sharing
         where group_id = p_group_id and device_id = p_device_id;
        delete from public.driver_locations
         where group_id = p_group_id and device_id = p_device_id;
    end if;
    return v_updated > 0;
end;
$$;

-- Finish one driver's run: remove that driver's GPS immediately, even when other
-- drivers have not finished yet. Preserve the existing three-driver board reset rule.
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
    perform pg_advisory_xact_lock(hashtext(p_group_id::text || ':' || p_device_id));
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
        delete from public.driver_location_sharing
         where group_id = p_group_id and device_id = p_device_id;
        delete from public.driver_locations
         where group_id = p_group_id and device_id = p_device_id;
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
                delete from public.driver_location_sharing where group_id = p_group_id;
                delete from public.driver_locations where group_id = p_group_id;
            end if;
        end if;
    end if;
    return v_updated > 0;
end;
$$;

-- Admin force-release for one seat also turns off that device's GPS publication.
create or replace function public.admin_force_release_driver(
    p_group_id uuid,
    p_driver_number smallint
)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
declare
    v_device record;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    if p_driver_number not between 1 and 3 then
        raise exception 'Некорректный водитель';
    end if;
    for v_device in
        select device_id from public.driver_leases
         where group_id = p_group_id and driver_number = p_driver_number and device_id is not null
    loop
        perform pg_advisory_xact_lock(hashtext(p_group_id::text || ':' || v_device.device_id));
    end loop;
    update public.driver_leases
       set active = false, lease_token_hash = null, lease_until = null
     where group_id = p_group_id and driver_number = p_driver_number;
    delete from public.driver_location_sharing s
     where s.group_id = p_group_id and s.device_id in (
        select device_id from public.driver_leases
         where group_id = p_group_id and driver_number = p_driver_number and device_id is not null
     );
    delete from public.driver_locations
     where group_id = p_group_id and driver_number = p_driver_number;
    delete from public.shared_documents
     where group_id = p_group_id and document_key = 'trip:' || p_driver_number::text;
    return true;
end;
$$;

-- Admin reset-all clears sharing gates and points for every device in the group.
create or replace function public.admin_reset_driver_sessions(p_group_id uuid)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
declare
    v_device record;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    for v_device in
        select distinct device_id from public.driver_leases
         where group_id = p_group_id and device_id is not null
    loop
        perform pg_advisory_xact_lock(hashtext(p_group_id::text || ':' || v_device.device_id));
    end loop;
    update public.driver_leases
       set active = false, lease_token_hash = null, lease_until = null
     where group_id = p_group_id;
    delete from public.driver_location_sharing where group_id = p_group_id;
    delete from public.driver_locations where group_id = p_group_id;
    delete from public.shared_documents
     where group_id = p_group_id and document_key in ('trip:1', 'trip:2', 'trip:3');
    return true;
end;
$$;

-- Disabling a device must also remove its own GPS point and sharing permission.
create or replace function public.admin_set_device_active(
    p_group_id uuid,
    p_device_id text,
    p_active boolean
)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
declare
    v_count integer;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    perform pg_advisory_xact_lock(hashtext(p_group_id::text || ':' || p_device_id));
    update public.devices
       set active = p_active,
           disabled_at = case when p_active then null else now() end
     where group_id = p_group_id and device_id = p_device_id;
    get diagnostics v_count = row_count;
    if v_count = 0 then raise exception 'Устройство не найдено'; end if;

    if not p_active then
        delete from public.shared_documents d
         where d.group_id = p_group_id
           and d.document_key in (
               select 'trip:' || l.driver_number::text
                 from public.driver_leases l
                where l.group_id = p_group_id and l.device_id = p_device_id
           );
        update public.driver_leases
           set active = false, lease_token_hash = null, lease_until = null
         where group_id = p_group_id and device_id = p_device_id;
        delete from public.driver_location_sharing
         where group_id = p_group_id and device_id = p_device_id;
        delete from public.driver_locations
         where group_id = p_group_id and device_id = p_device_id;
    end if;
    return true;
end;
$$;

-- Permanent device deletion also removes the sharing gate, in addition to the GPS point.
create or replace function public.admin_delete_device(
    p_group_id uuid,
    p_device_id text
)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
declare
    v_deleted integer;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    perform pg_advisory_xact_lock(hashtext(p_group_id::text || ':' || p_device_id));
    if p_device_id is null or length(trim(p_device_id)) = 0 then
        raise exception 'Не указано устройство';
    end if;

    update public.driver_leases
       set active = false,
           device_id = null,
           lease_token_hash = null,
           lease_until = null,
           shift_day = null,
           claimed_at = null,
           last_heartbeat_at = now()
     where group_id = p_group_id and device_id = p_device_id;

    delete from public.driver_location_sharing
     where group_id = p_group_id and device_id = p_device_id;
    delete from public.driver_locations
     where group_id = p_group_id and device_id = p_device_id;

    update public.enrollment_codes
       set used_by_device_id = null
     where group_id = p_group_id and used_by_device_id = p_device_id;
    update public.bootstrap_pairings
       set used_by_device_id = null
     where group_id = p_group_id and used_by_device_id = p_device_id;
    delete from public.devices
     where group_id = p_group_id and device_id = p_device_id;
    get diagnostics v_deleted = row_count;
    return v_deleted = 1;
end;
$$;

-- Daily safety net also clears orphaned sharing permissions/points after the 07:00
-- business-day cutoff or whenever the corresponding driver lease is no longer active.
create or replace function public.clear_expired_driver_locations(p_group_id uuid)
returns integer
language plpgsql
security definer
set search_path = public
as $$
declare
    v_zone text;
    v_day date;
    v_cutoff timestamptz;
    v_deleted integer;
begin
    select coalesce(time_zone, 'Europe/Moscow') into v_zone
      from public.driver_groups where id = p_group_id;
    v_zone := coalesce(v_zone, 'Europe/Moscow');
    v_day := public.group_business_day(p_group_id);
    v_cutoff := ((v_day::timestamp + interval '7 hours') at time zone v_zone);

    delete from public.driver_locations l
     where l.group_id = p_group_id
       and (
            l.recorded_at < v_cutoff
            or not exists (
                select 1 from public.driver_leases d
                 where d.group_id = l.group_id
                   and d.device_id = l.device_id
                   and d.driver_number = l.driver_number
                   and d.active = true
                   and d.lease_until > now()
                   and d.shift_day = v_day
            )
       );
    get diagnostics v_deleted = row_count;

    delete from public.driver_location_sharing s
     where s.group_id = p_group_id
       and not exists (
            select 1 from public.driver_leases d
             where d.group_id = s.group_id
               and d.device_id = s.device_id
               and d.driver_number = s.driver_number
               and d.lease_token_hash = s.lease_token_hash
               and d.active = true
               and d.lease_until > now()
               and d.shift_day = v_day
       );
    return v_deleted;
end;
$$;

-- Keep the one-minute job installed by the preceding migration but make sure its
-- maintenance function invokes both the board reset and the GPS cleanup.
create or replace function public.maintain_all_delivery_boards()
returns integer
language plpgsql
security definer
set search_path = public
as $$
declare
    v_group record;
    v_count integer := 0;
begin
    for v_group in select id from public.driver_groups loop
        perform public.maintain_delivery_board(v_group.id);
        perform public.clear_expired_driver_locations(v_group.id);
        v_count := v_count + 1;
    end loop;
    return v_count;
end;
$$;

-- Remove legacy points that predate the explicit per-screen sharing gate. They will
-- be recreated when an updated app opens its processed shared list and enables GPS.
delete from public.driver_locations l
 where not exists (
    select 1 from public.driver_location_sharing s
     where s.group_id = l.group_id
       and s.device_id = l.device_id
       and s.driver_number = l.driver_number
       and s.enabled = true
 );

delete from public.driver_location_sharing s
 where not exists (
    select 1 from public.driver_leases d
     where d.group_id = s.group_id
       and d.device_id = s.device_id
       and d.driver_number = s.driver_number
       and d.lease_token_hash = s.lease_token_hash
       and d.active = true
       and d.lease_until > now()
       and d.shift_day = public.group_business_day(s.group_id)
 );

revoke all on function public.set_driver_location_sharing(uuid, text, smallint, text, boolean) from public, anon, authenticated;
revoke all on function public.upsert_driver_location(uuid, text, text, smallint, double precision, double precision, double precision, double precision, double precision) from public, anon, authenticated;
revoke all on function public.clear_own_driver_location(uuid, text) from public, anon, authenticated;
revoke all on function public.release_driver(uuid, smallint, text, text) from public, anon, authenticated;
revoke all on function public.finish_driver_trip(uuid, smallint, text, text) from public, anon, authenticated;
revoke all on function public.admin_force_release_driver(uuid, smallint) from public, anon, authenticated;
revoke all on function public.admin_reset_driver_sessions(uuid) from public, anon, authenticated;
revoke all on function public.admin_set_device_active(uuid, text, boolean) from public, anon, authenticated;
revoke all on function public.admin_delete_device(uuid, text) from public, anon, authenticated;
revoke all on function public.clear_expired_driver_locations(uuid) from public, anon, authenticated;
revoke all on function public.maintain_all_delivery_boards() from public, anon, authenticated;

grant execute on function public.set_driver_location_sharing(uuid, text, smallint, text, boolean) to service_role;
grant execute on function public.upsert_driver_location(uuid, text, text, smallint, double precision, double precision, double precision, double precision, double precision) to service_role;
grant execute on function public.clear_own_driver_location(uuid, text) to service_role;
grant execute on function public.release_driver(uuid, smallint, text, text) to service_role;
grant execute on function public.finish_driver_trip(uuid, smallint, text, text) to service_role;
grant execute on function public.admin_force_release_driver(uuid, smallint) to service_role;
grant execute on function public.admin_reset_driver_sessions(uuid) to service_role;
grant execute on function public.admin_set_device_active(uuid, text, boolean) to service_role;
grant execute on function public.admin_delete_device(uuid, text) to service_role;
grant execute on function public.clear_expired_driver_locations(uuid) to service_role;
grant execute on function public.maintain_all_delivery_boards() to service_role;

notify pgrst, 'reload schema';
commit;
