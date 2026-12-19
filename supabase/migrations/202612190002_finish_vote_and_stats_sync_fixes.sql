-- Kveli Delivery: reset stale completion votes when a driver starts a new session,
-- clear them on administrative session resets, and merge statistics by updatedAt.
-- This migration intentionally changes only these server-side behaviors.
begin;

-- A new claim starts a new work cycle for this driver. Serialize it with finish
-- operations so an old completion vote cannot survive a successful re-claim.
create or replace function public.claim_driver(
    p_group_id uuid,
    p_driver_number smallint,
    p_device_id text,
    p_lease_token_hash text,
    p_lease_seconds integer default 43200
)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
    v_device public.devices%rowtype;
    v_lease public.driver_leases%rowtype;
    v_day date;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    if p_driver_number not between 1 and 3 then
        return jsonb_build_object('ok', false, 'reason', 'invalid_driver');
    end if;
    perform public.expire_driver_leases(p_group_id);
    select * into v_device from public.devices
     where device_id = p_device_id and group_id = p_group_id and active = true
     for update;
    if not found then
        return jsonb_build_object('ok', false, 'reason', 'device_not_authorized');
    end if;
    if exists (
        select 1 from public.driver_leases
         where group_id = p_group_id and active = true and device_id = p_device_id
           and driver_number <> p_driver_number
    ) then
        return jsonb_build_object('ok', false, 'reason', 'device_already_holds_slot');
    end if;
    select * into v_lease from public.driver_leases
     where group_id = p_group_id and driver_number = p_driver_number
     for update;
    if found and v_lease.active and v_lease.device_id <> p_device_id then
        select display_name, device_model into v_device.display_name, v_device.device_model
          from public.devices where device_id = v_lease.device_id;
        return jsonb_build_object(
            'ok', false,
            'reason', 'busy',
            'display_name', v_device.display_name,
            'device_model', v_device.device_model
        );
    end if;
    v_day := public.group_business_day(p_group_id);
    insert into public.driver_leases (
        group_id, driver_number, device_id, lease_token_hash, active,
        shift_day, claimed_at, last_heartbeat_at, lease_until
    ) values (
        p_group_id, p_driver_number, p_device_id, p_lease_token_hash, true,
        v_day, now(), now(), now() + make_interval(secs => greatest(60, least(p_lease_seconds, 43200)))
    )
    on conflict (group_id, driver_number) do update set
        device_id = excluded.device_id,
        lease_token_hash = excluded.lease_token_hash,
        active = true,
        shift_day = excluded.shift_day,
        claimed_at = now(),
        last_heartbeat_at = now(),
        lease_until = excluded.lease_until;

    -- The driver has explicitly started a fresh session; an earlier finish vote
    -- must not count toward the next three-driver board reset.
    delete from public.delivery_board_finishes
     where group_id = p_group_id
       and business_day = v_day
       and driver_number = p_driver_number;

    update public.devices set last_seen_at = now() where device_id = p_device_id;
    return jsonb_build_object(
        'ok', true,
        'lease_until', (now() + make_interval(secs => greatest(60, least(p_lease_seconds, 43200))))
    );
end;
$$;

-- A forced release is an administrative cancellation, not a successful finish.
-- Remove that driver's vote so it cannot complete a later reset cycle.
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
    v_day date;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    if p_driver_number not between 1 and 3 then
        raise exception 'Некорректный водитель';
    end if;
    v_day := public.group_business_day(p_group_id);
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
    delete from public.delivery_board_finishes
     where group_id = p_group_id
       and business_day = v_day
       and driver_number = p_driver_number;
    return true;
end;
$$;

-- Resetting all work sessions also resets the completion cycle. Keep the existing
-- lease, location-sharing, GPS and per-driver trip cleanup behavior intact.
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
    delete from public.delivery_board_finishes where group_id = p_group_id;
    return true;
end;
$$;

-- Statistics are snapshots keyed by source hash. A later supersede/update of the
-- same snapshot must win even though its original createdAt remains unchanged.
create or replace function public.sync_merge_document(
    p_group_id uuid,
    p_document_key text,
    p_payload jsonb,
    p_expected_revision bigint,
    p_device_id text,
    p_lease_token_hash text
)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
    v_current public.shared_documents%rowtype;
    v_next jsonb;
    v_revision bigint;
    v_driver_number smallint;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    if p_document_key not in ('employees', 'stats', 'stats_shared_v2', 'trip:1', 'trip:2', 'trip:3') then
        raise exception 'Недопустимый ключ документа';
    end if;
    if p_payload is null then raise exception 'Пустой документ'; end if;
    if not exists (
        select 1 from public.devices
         where group_id = p_group_id and device_id = p_device_id and active = true
    ) then
        raise exception 'Устройство не авторизовано';
    end if;
    select driver_number into v_driver_number
      from public.driver_leases
     where group_id = p_group_id and device_id = p_device_id
       and lease_token_hash = p_lease_token_hash
       and active = true and lease_until > now()
       and shift_day = public.group_business_day(p_group_id)
     for update;
    if not found then raise exception 'Нет действующего рабочего места для синхронизации'; end if;
    if p_document_key like 'trip:%'
       and v_driver_number <> split_part(p_document_key, ':', 2)::smallint then
        raise exception 'Нет права на изменение этого развоза';
    end if;
    if p_document_key like 'trip:%' then
        if coalesce((p_payload->>'active')::boolean, false) is not true
           or coalesce((p_payload->>'driverNumber')::integer, -1) <> split_part(p_document_key, ':', 2)::integer
           or coalesce(p_payload->>'businessDay', '') <> public.group_business_day(p_group_id)::text then
            raise exception 'Документ поездки не соответствует водительскому месту или рабочему дню';
        end if;
    end if;
    insert into public.shared_documents(group_id, document_key, payload, revision)
    values (
        p_group_id,
        p_document_key,
        case when p_document_key in ('employees', 'stats', 'stats_shared_v2') then '[]'::jsonb else '{}'::jsonb end,
        0
    )
    on conflict (group_id, document_key) do nothing;
    select * into v_current from public.shared_documents
     where group_id = p_group_id and document_key = p_document_key
     for update;

    if p_document_key = 'employees' then
        if jsonb_typeof(p_payload) <> 'array' then raise exception 'employees должен быть массивом'; end if;
        select coalesce(jsonb_agg(item order by item_key), '[]'::jsonb) into v_next
        from (
            select distinct on (item_key) item_key, item
            from (
                select
                    coalesce(value->>'key', lower(trim(coalesce(value->>'name',''))) || '|' || lower(trim(coalesce(value->>'address','')))) as item_key,
                    value as item,
                    coalesce((value->>'addedAt')::bigint, 0) as stamp
                from jsonb_array_elements(coalesce(v_current.payload, '[]'::jsonb) || p_payload)
            ) all_items
            order by item_key, stamp desc
        ) merged;
    elsif p_document_key in ('stats', 'stats_shared_v2') then
        if jsonb_typeof(p_payload) <> 'array' then raise exception 'stats должен быть массивом'; end if;
        select coalesce(jsonb_agg(item order by item_stamp, item_key), '[]'::jsonb) into v_next
        from (
            select distinct on (item_key) item_key, item, item_stamp
            from (
                select value->>'hash' as item_key,
                       value as item,
                       case when coalesce(value->>'updatedAt', '') ~ '^[0-9]+$'
                            then (value->>'updatedAt')::bigint
                            when coalesce(value->>'createdAt', '') ~ '^[0-9]+$'
                            then (value->>'createdAt')::bigint
                            else 0 end as item_stamp,
                       0 as source_order
                  from jsonb_array_elements(coalesce(v_current.payload, '[]'::jsonb))
                union all
                select value->>'hash' as item_key,
                       value as item,
                       case when coalesce(value->>'updatedAt', '') ~ '^[0-9]+$'
                            then (value->>'updatedAt')::bigint
                            when coalesce(value->>'createdAt', '') ~ '^[0-9]+$'
                            then (value->>'createdAt')::bigint
                            else 0 end as item_stamp,
                       1 as source_order
                  from jsonb_array_elements(p_payload)
            ) all_items
            where item_key is not null and item_key <> ''
            order by item_key, item_stamp desc, source_order desc
        ) merged;
    else
        if p_expected_revision is null or p_expected_revision <> v_current.revision then
            return jsonb_build_object('ok', true, 'conflict', true, 'revision', v_current.revision, 'payload', v_current.payload);
        end if;
        v_next := p_payload;
    end if;

    v_revision := v_current.revision + 1;
    update public.shared_documents
       set payload = v_next, revision = v_revision, updated_at = now(), updated_by = p_device_id
     where group_id = p_group_id and document_key = p_document_key;
    return jsonb_build_object('ok', true, 'conflict', false, 'revision', v_revision, 'payload', v_next);
end;
$$;

revoke all on function public.claim_driver(uuid, smallint, text, text, integer) from public, anon, authenticated;
revoke all on function public.admin_force_release_driver(uuid, smallint) from public, anon, authenticated;
revoke all on function public.admin_reset_driver_sessions(uuid) from public, anon, authenticated;
revoke all on function public.sync_merge_document(uuid, text, jsonb, bigint, text, text) from public, anon, authenticated;
grant execute on function public.claim_driver(uuid, smallint, text, text, integer) to service_role;
grant execute on function public.admin_force_release_driver(uuid, smallint) to service_role;
grant execute on function public.admin_reset_driver_sessions(uuid) to service_role;
grant execute on function public.sync_merge_document(uuid, text, jsonb, bigint, text, text) to service_role;

notify pgrst, 'reload schema';
commit;
