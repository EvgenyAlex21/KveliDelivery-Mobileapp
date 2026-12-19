-- Kveli Delivery: idempotent repair for original-list submissions, live locations,
-- and permanent device deletion. Run this migration once in Supabase SQL Editor.
-- Safe to re-run if some objects were already created by earlier partial setup.

begin;

-- The mobile app uses these tables when it submits a source list and shares live GPS.
create table if not exists public.delivery_list_submissions (
    id uuid primary key default gen_random_uuid(),
    group_id uuid not null references public.driver_groups(id) on delete cascade,
    business_day date not null,
    device_id text not null,
    driver_number smallint not null check (driver_number between 1 and 3),
    content_hash text not null,
    payload jsonb not null,
    status text not null check (status in ('accepted', 'duplicate', 'conflict', 'superseded')),
    created_at timestamptz not null default now()
);

create index if not exists delivery_list_submissions_day_idx
    on public.delivery_list_submissions(group_id, business_day, created_at desc);

create table if not exists public.delivery_list_heads (
    group_id uuid not null references public.driver_groups(id) on delete cascade,
    business_day date not null,
    accepted_submission_id uuid references public.delivery_list_submissions(id),
    accepted_hash text not null,
    accepted_by_device text not null,
    accepted_at timestamptz not null default now(),
    revision bigint not null default 1,
    primary key (group_id, business_day)
);

create table if not exists public.driver_locations (
    group_id uuid not null references public.driver_groups(id) on delete cascade,
    device_id text not null,
    driver_number smallint not null check (driver_number between 1 and 3),
    latitude double precision not null check (latitude between -90 and 90),
    longitude double precision not null check (longitude between -180 and 180),
    accuracy_m double precision,
    bearing double precision,
    speed_mps double precision,
    recorded_at timestamptz not null default now(),
    primary key (group_id, device_id)
);

create index if not exists driver_locations_day_idx
    on public.driver_locations(group_id, recorded_at desc);

alter table public.delivery_list_submissions enable row level security;
alter table public.delivery_list_heads enable row level security;
alter table public.driver_locations enable row level security;

-- First accepted list wins for the current 07:00-based business day.
create or replace function public.submit_delivery_list(
    p_group_id uuid,
    p_device_id text,
    p_lease_token_hash text,
    p_driver_number smallint,
    p_payload jsonb,
    p_content_hash text
)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
    v_day date;
    v_head public.delivery_list_heads%rowtype;
    v_id uuid;
    v_status text;
    v_revision bigint;
begin
    v_day := public.group_business_day(p_group_id);
    perform pg_advisory_xact_lock(hashtext(p_group_id::text || ':' || v_day::text));
    perform public.expire_driver_leases(p_group_id);

    if p_driver_number not between 1 and 3 then
        raise exception 'Некорректный номер водителя';
    end if;
    if p_payload is null or jsonb_typeof(p_payload) <> 'object' then
        raise exception 'Некорректный исходный список';
    end if;
    if p_content_hash is null or length(p_content_hash) < 16 then
        raise exception 'Некорректная контрольная сумма списка';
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
        raise exception 'Нет активного места';
    end if;

    select * into v_head
    from public.delivery_list_heads
    where group_id = p_group_id and business_day = v_day
    for update;

    if not found then
        insert into public.delivery_list_submissions(
            group_id, business_day, device_id, driver_number, content_hash, payload, status
        ) values (
            p_group_id, v_day, p_device_id, p_driver_number, p_content_hash, p_payload, 'accepted'
        ) returning id into v_id;

        insert into public.delivery_list_heads(
            group_id, business_day, accepted_submission_id, accepted_hash, accepted_by_device
        ) values (
            p_group_id, v_day, v_id, p_content_hash, p_device_id
        ) returning revision into v_revision;

        return jsonb_build_object(
            'status', 'accepted', 'submission_id', v_id,
            'revision', v_revision, 'accepted_by', p_device_id
        );
    end if;

    if v_head.accepted_hash = p_content_hash then
        v_status := 'duplicate';
    else
        v_status := 'conflict';
    end if;

    insert into public.delivery_list_submissions(
        group_id, business_day, device_id, driver_number, content_hash, payload, status
    ) values (
        p_group_id, v_day, p_device_id, p_driver_number, p_content_hash, p_payload, v_status
    ) returning id into v_id;

    return jsonb_build_object(
        'status', v_status,
        'submission_id', v_id,
        'revision', v_head.revision,
        'accepted_by', v_head.accepted_by_device,
        'accepted_hash', v_head.accepted_hash
    );
end;
$$;

create or replace function public.pull_delivery_list_submissions(
    p_group_id uuid,
    p_device_id text,
    p_lease_token_hash text
)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
    v_day date;
begin
    perform public.expire_driver_leases(p_group_id);
    if not exists (
        select 1 from public.devices
        where group_id = p_group_id and device_id = p_device_id and active = true
    ) then
        raise exception 'Устройство не авторизовано';
    end if;
    if not exists (
        select 1 from public.driver_leases
        where group_id = p_group_id and device_id = p_device_id
          and lease_token_hash = p_lease_token_hash
          and active = true and lease_until > now()
          and shift_day = public.group_business_day(p_group_id)
    ) then
        raise exception 'Нет активного места';
    end if;

    v_day := public.group_business_day(p_group_id);
    return coalesce((
        select jsonb_agg(jsonb_build_object(
            'id', s.id,
            'driver_number', s.driver_number,
            'status', s.status,
            'created_at', s.created_at,
            'payload', s.payload,
            'device_id', s.device_id
        ) order by s.created_at desc)
        from public.delivery_list_submissions s
        where s.group_id = p_group_id and s.business_day = v_day
    ), '[]'::jsonb);
end;
$$;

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
begin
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
        where group_id = p_group_id and device_id = p_device_id
          and driver_number = p_driver_number
          and lease_token_hash = p_lease_token_hash
          and active = true and lease_until > now()
          and shift_day = public.group_business_day(p_group_id)
    ) then
        raise exception 'Нет активной водительской смены';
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
    if not exists (
        select 1 from public.devices
        where group_id = p_group_id and device_id = p_device_id and active = true
    ) then
        raise exception 'Устройство не авторизовано';
    end if;
    if not exists (
        select 1 from public.driver_leases
        where group_id = p_group_id and device_id = p_device_id
          and lease_token_hash = p_lease_token_hash
          and active = true and lease_until > now()
          and shift_day = public.group_business_day(p_group_id)
    ) then
        raise exception 'Нет активной водительской смены';
    end if;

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
          on d.group_id = l.group_id and d.device_id = l.device_id
        where l.group_id = p_group_id
          and d.active = true
          and l.recorded_at > now() - interval '10 minutes'
    ), '[]'::jsonb);
end;
$$;

-- Permanent device deletion also releases its slot and removes GPS history.
-- Keep the shared delivery board and audit trail intact.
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

revoke all on function public.submit_delivery_list(uuid, text, text, smallint, jsonb, text) from public, anon, authenticated;
revoke all on function public.pull_delivery_list_submissions(uuid, text, text) from public, anon, authenticated;
revoke all on function public.upsert_driver_location(uuid, text, text, smallint, double precision, double precision, double precision, double precision, double precision) from public, anon, authenticated;
revoke all on function public.pull_driver_locations(uuid, text, text) from public, anon, authenticated;
revoke all on function public.admin_delete_device(uuid, text) from public, anon, authenticated;

grant execute on function public.submit_delivery_list(uuid, text, text, smallint, jsonb, text) to service_role;
grant execute on function public.pull_delivery_list_submissions(uuid, text, text) to service_role;
grant execute on function public.upsert_driver_location(uuid, text, text, smallint, double precision, double precision, double precision, double precision, double precision) to service_role;
grant execute on function public.pull_driver_locations(uuid, text, text) to service_role;
grant execute on function public.admin_delete_device(uuid, text) to service_role;

notify pgrst, 'reload schema';
commit;
