-- Shared driver workspace for Kveli Delivery.
-- All operational data is accessed through Edge Functions using the service role.

create extension if not exists pgcrypto;

create table if not exists public.driver_groups (
    id uuid primary key default '00000000-0000-4000-8000-000000000001',
    name text not null default 'Развоз Квели',
    time_zone text not null default 'Europe/Moscow',
    created_at timestamptz not null default now()
);

insert into public.driver_groups (id, name, time_zone)
values ('00000000-0000-4000-8000-000000000001', 'Развоз Квели', 'Europe/Moscow')
on conflict (id) do nothing;

create table if not exists public.devices (
    device_id text primary key,
    group_id uuid not null references public.driver_groups(id) on delete cascade,
    display_name text not null,
    device_model text not null default 'Android',
    token_hash text not null unique,
    active boolean not null default true,
    created_at timestamptz not null default now(),
    last_seen_at timestamptz,
    disabled_at timestamptz
);

create index if not exists devices_group_active_idx on public.devices(group_id, active);

create table if not exists public.driver_leases (
    group_id uuid not null references public.driver_groups(id) on delete cascade,
    driver_number smallint not null check (driver_number between 1 and 3),
    device_id text references public.devices(device_id) on delete set null,
    lease_token_hash text,
    active boolean not null default false,
    shift_day date,
    claimed_at timestamptz,
    last_heartbeat_at timestamptz,
    lease_until timestamptz,
    primary key (group_id, driver_number)
);

create index if not exists driver_leases_active_idx on public.driver_leases(group_id, active, lease_until);

create table if not exists public.shared_documents (
    group_id uuid not null references public.driver_groups(id) on delete cascade,
    document_key text not null check (document_key in ('employees', 'stats', 'trip:1', 'trip:2', 'trip:3')),
    payload jsonb not null default '{}'::jsonb,
    revision bigint not null default 0,
    updated_at timestamptz not null default now(),
    updated_by text,
    primary key (group_id, document_key)
);

create table if not exists public.enrollment_codes (
    id uuid primary key default gen_random_uuid(),
    group_id uuid not null references public.driver_groups(id) on delete cascade,
    code_hash text not null unique,
    created_by text,
    created_at timestamptz not null default now(),
    expires_at timestamptz not null,
    used_at timestamptz,
    used_by_device_id text
);

create table if not exists public.bootstrap_pairings (
    group_id uuid primary key references public.driver_groups(id) on delete cascade,
    code_hash text not null,
    used_at timestamptz,
    used_by_device_id text
);

create table if not exists public.admin_sessions (
    token_hash text primary key,
    created_at timestamptz not null default now(),
    expires_at timestamptz not null,
    revoked_at timestamptz
);

create table if not exists public.admin_login_throttles (
    ip_hash text primary key,
    window_started_at timestamptz not null default now(),
    attempts integer not null default 0,
    blocked_until timestamptz
);

create table if not exists public.admin_audit (
    id bigserial primary key,
    group_id uuid not null references public.driver_groups(id) on delete cascade,
    action text not null,
    target text,
    details jsonb not null default '{}'::jsonb,
    created_at timestamptz not null default now()
);

create or replace function public.group_business_day(p_group_id uuid)
returns date
language plpgsql
stable
security definer
set search_path = public
as $$
declare
    v_zone text;
    v_local timestamp;
begin
    select time_zone into v_zone from public.driver_groups where id = p_group_id;
    v_zone := coalesce(v_zone, 'Europe/Moscow');
    v_local := now() at time zone v_zone;
    if v_local::time < time '07:00' then
        return v_local::date - 1;
    end if;
    return v_local::date;
end;
$$;

create or replace function public.expire_driver_leases(p_group_id uuid)
returns integer
language plpgsql
security definer
set search_path = public
as $$
declare
    v_count integer;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    -- At the 07:00 business-day boundary, discard stale trip snapshots as well
    -- as releasing their leases. Ordinary lease timeouts keep snapshots resumable.
    delete from public.shared_documents d
     using public.driver_leases l
     where d.group_id = p_group_id
       and d.document_key = 'trip:' || l.driver_number::text
       and l.group_id = p_group_id
       and l.shift_day is not null
       and l.shift_day <> public.group_business_day(p_group_id);

    update public.driver_leases
       set active = false,
           lease_token_hash = null,
           lease_until = null
     where group_id = p_group_id
       and active = true
       and (lease_until <= now() or shift_day <> public.group_business_day(p_group_id));
    get diagnostics v_count = row_count;
    return v_count;
end;
$$;

create or replace function public.expire_all_driver_leases()
returns integer
language plpgsql
security definer
set search_path = public
as $$
declare
    v_group record;
    v_total integer := 0;
begin
    for v_group in select id from public.driver_groups loop
        v_total := v_total + public.expire_driver_leases(v_group.id);
    end loop;
    return v_total;
end;
$$;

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
    update public.devices set last_seen_at = now() where device_id = p_device_id;
    return jsonb_build_object(
        'ok', true,
        'lease_until', (now() + make_interval(secs => greatest(60, least(p_lease_seconds, 43200))))
    );
end;
$$;

create or replace function public.heartbeat_driver(
    p_group_id uuid,
    p_driver_number smallint,
    p_device_id text,
    p_lease_token_hash text,
    p_lease_seconds integer default 43200
)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
declare
    v_updated integer;
begin
    perform public.expire_driver_leases(p_group_id);
    update public.driver_leases
       set last_heartbeat_at = now(),
           lease_until = now() + make_interval(secs => greatest(60, least(p_lease_seconds, 43200)))
     where group_id = p_group_id
       and driver_number = p_driver_number
       and device_id = p_device_id
       and lease_token_hash = p_lease_token_hash
       and active = true
       and shift_day = public.group_business_day(p_group_id)
       and lease_until > now();
    get diagnostics v_updated = row_count;
    if v_updated > 0 then update public.devices set last_seen_at = now() where device_id = p_device_id; end if;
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
       set active = false, lease_token_hash = null, lease_until = null
     where group_id = p_group_id and driver_number = p_driver_number
       and device_id = p_device_id and lease_token_hash = p_lease_token_hash
       and active = true;
    get diagnostics v_updated = row_count;
    return v_updated > 0;
end;
$$;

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
    if p_document_key not in ('employees', 'stats', 'trip:1', 'trip:2', 'trip:3') then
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
    values (p_group_id, p_document_key, case when p_document_key in ('employees', 'stats') then '[]'::jsonb else '{}'::jsonb end, 0)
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
    elsif p_document_key = 'stats' then
        if jsonb_typeof(p_payload) <> 'array' then raise exception 'stats должен быть массивом'; end if;
        select coalesce(jsonb_agg(item order by item_stamp), '[]'::jsonb) into v_next
        from (
            select distinct on (item_key) item_key, item, item_stamp
            from (
                select value->>'hash' as item_key, value as item,
                       coalesce((value->>'createdAt')::bigint, 0) as item_stamp
                from jsonb_array_elements(coalesce(v_current.payload, '[]'::jsonb) || p_payload)
            ) all_items
            where item_key is not null and item_key <> ''
            order by item_key, item_stamp desc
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


create or replace function public.sync_pull_documents(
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
    v_documents jsonb;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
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
        raise exception 'Для доступа к общей базе сначала займите свободное место водителя';
    end if;
    select coalesce(
        jsonb_agg(jsonb_build_object(
            'document_key', document_key,
            'payload', payload,
            'revision', revision,
            'updated_at', updated_at
        ) order by document_key),
        '[]'::jsonb
    ) into v_documents
    from public.shared_documents
    where group_id = p_group_id;
    return v_documents;
end;
$$;

create or replace function public.sync_delete_trip_document(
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
    if p_driver_number not between 1 and 3 then
        raise exception 'Некорректный водитель';
    end if;
    if not exists (
        select 1 from public.devices
         where group_id = p_group_id and device_id = p_device_id and active = true
    ) or not exists (
        select 1 from public.driver_leases
         where group_id = p_group_id and driver_number = p_driver_number
           and device_id = p_device_id and lease_token_hash = p_lease_token_hash
           and active = true and lease_until > now()
           and shift_day = public.group_business_day(p_group_id)
    ) then
        raise exception 'Нет права на удаление этого развоза';
    end if;
    delete from public.shared_documents
     where group_id = p_group_id and document_key = 'trip:' || p_driver_number::text;
    get diagnostics v_updated = row_count;
    return v_updated > 0;
end;
$$;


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
    v_consumed integer;
    v_written integer;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    select * into v_existing from public.devices where device_id = p_device_id for update;
    -- Safe retry: if the previous enrollment committed but its HTTP response was lost,
    -- the Android app retries with the same locally encrypted random token.
    if found and v_existing.group_id = p_group_id and v_existing.active and v_existing.token_hash = p_token_hash then
        update public.devices set last_seen_at = now(), display_name = p_display_name, device_model = p_device_model
         where device_id = p_device_id;
        return true;
    end if;
    if found and v_existing.active then return false; end if;

    if p_is_bootstrap then
        insert into public.bootstrap_pairings(group_id, code_hash)
        values (p_group_id, p_code_hash)
        on conflict (group_id) do nothing;
        update public.bootstrap_pairings
           set used_at = now(), used_by_device_id = p_device_id
         where group_id = p_group_id and code_hash = p_code_hash and used_at is null;
        get diagnostics v_consumed = row_count;
    else
        update public.enrollment_codes
           set used_at = now(), used_by_device_id = p_device_id
         where group_id = p_group_id and code_hash = p_code_hash
           and used_at is null and expires_at > now();
        get diagnostics v_consumed = row_count;
    end if;
    if v_consumed <> 1 then return false; end if;

    insert into public.devices (
        device_id, group_id, display_name, device_model, token_hash, active,
        created_at, last_seen_at, disabled_at
    ) values (
        p_device_id, p_group_id, p_display_name, p_device_model, p_token_hash, true,
        now(), now(), null
    )
    on conflict (device_id) do update set
        group_id = excluded.group_id,
        display_name = excluded.display_name,
        device_model = excluded.device_model,
        token_hash = excluded.token_hash,
        active = true,
        last_seen_at = now(),
        disabled_at = null
    where public.devices.active = false and public.devices.group_id = excluded.group_id;
    get diagnostics v_written = row_count;
    return v_written = 1;
end;
$$;

create or replace function public.consume_bootstrap_pairing(p_group_id uuid, p_code_hash text, p_device_id text)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
declare v_updated integer;
begin
    insert into public.bootstrap_pairings(group_id, code_hash)
    values (p_group_id, p_code_hash)
    on conflict (group_id) do nothing;
    update public.bootstrap_pairings
       set used_at = now(), used_by_device_id = p_device_id
     where group_id = p_group_id and code_hash = p_code_hash and used_at is null;
    get diagnostics v_updated = row_count;
    return v_updated = 1;
end;
$$;

create or replace function public.consume_enrollment_code(p_group_id uuid, p_code_hash text, p_device_id text)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
declare v_updated integer;
begin
    update public.enrollment_codes
       set used_at = now(), used_by_device_id = p_device_id
     where group_id = p_group_id and code_hash = p_code_hash
       and used_at is null and expires_at > now();
    get diagnostics v_updated = row_count;
    return v_updated = 1;
end;
$$;

create or replace function public.allow_admin_login(p_ip_hash text)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
declare
    v_attempt public.admin_login_throttles%rowtype;
begin
    insert into public.admin_login_throttles(ip_hash, window_started_at, attempts)
    values (p_ip_hash, now(), 0)
    on conflict (ip_hash) do nothing;

    select * into v_attempt from public.admin_login_throttles
     where ip_hash = p_ip_hash for update;

    if v_attempt.blocked_until is not null and v_attempt.blocked_until > now() then
        return false;
    end if;
    if v_attempt.window_started_at < now() - interval '15 minutes' then
        update public.admin_login_throttles
           set window_started_at = now(), attempts = 1, blocked_until = null
         where ip_hash = p_ip_hash;
        return true;
    end if;
    if v_attempt.attempts >= 5 then
        update public.admin_login_throttles
           set blocked_until = now() + interval '15 minutes'
         where ip_hash = p_ip_hash;
        return false;
    end if;
    update public.admin_login_throttles
       set attempts = attempts + 1
     where ip_hash = p_ip_hash;
    return true;
end;
$$;

create or replace function public.reset_admin_login_throttle(p_ip_hash text)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
begin
    update public.admin_login_throttles
       set window_started_at = now(), attempts = 0, blocked_until = null
     where ip_hash = p_ip_hash;
    return true;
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
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    update public.driver_leases
       set active = false, lease_token_hash = null, lease_until = null
     where group_id = p_group_id
       and driver_number = p_driver_number
       and device_id = p_device_id
       and lease_token_hash = p_lease_token_hash
       and active = true;
    get diagnostics v_updated = row_count;

    if v_updated > 0 then
        delete from public.shared_documents
         where group_id = p_group_id and document_key = 'trip:' || p_driver_number::text;
    end if;
    return v_updated > 0;
end;
$$;

create or replace function public.admin_force_release_driver(
    p_group_id uuid,
    p_driver_number smallint
)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    if p_driver_number not between 1 and 3 then
        raise exception 'Некорректный водитель';
    end if;
    update public.driver_leases
       set active = false, lease_token_hash = null, lease_until = null
     where group_id = p_group_id and driver_number = p_driver_number;
    delete from public.shared_documents
     where group_id = p_group_id and document_key = 'trip:' || p_driver_number::text;
    return true;
end;
$$;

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
    end if;
    return true;
end;
$$;

create or replace function public.admin_reset_driver_sessions(p_group_id uuid)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    update public.driver_leases
       set active = false, lease_token_hash = null, lease_until = null
     where group_id = p_group_id;
    delete from public.shared_documents
     where group_id = p_group_id and document_key in ('trip:1', 'trip:2', 'trip:3');
    return true;
end;
$$;

-- Keep application tables inaccessible to public/anon clients. Edge Functions use service_role.
alter table public.driver_groups enable row level security;
alter table public.devices enable row level security;
alter table public.driver_leases enable row level security;
alter table public.shared_documents enable row level security;
alter table public.enrollment_codes enable row level security;
alter table public.bootstrap_pairings enable row level security;
alter table public.admin_sessions enable row level security;
alter table public.admin_login_throttles enable row level security;
alter table public.admin_audit enable row level security;

revoke all on public.driver_groups, public.devices, public.driver_leases, public.shared_documents,
    public.enrollment_codes, public.bootstrap_pairings, public.admin_sessions, public.admin_login_throttles, public.admin_audit
from anon, authenticated;

grant all on public.driver_groups, public.devices, public.driver_leases, public.shared_documents,
    public.enrollment_codes, public.bootstrap_pairings, public.admin_sessions, public.admin_login_throttles, public.admin_audit
 to service_role;
grant usage, select on sequence public.admin_audit_id_seq to service_role;
revoke all on function public.group_business_day(uuid) from public, anon, authenticated;
revoke all on function public.expire_driver_leases(uuid) from public, anon, authenticated;
revoke all on function public.expire_all_driver_leases() from public, anon, authenticated;
revoke all on function public.claim_driver(uuid, smallint, text, text, integer) from public, anon, authenticated;
revoke all on function public.heartbeat_driver(uuid, smallint, text, text, integer) from public, anon, authenticated;
revoke all on function public.release_driver(uuid, smallint, text, text) from public, anon, authenticated;
revoke all on function public.sync_merge_document(uuid, text, jsonb, bigint, text, text) from public, anon, authenticated;
revoke all on function public.sync_pull_documents(uuid, text, text) from public, anon, authenticated;
revoke all on function public.sync_delete_trip_document(uuid, smallint, text, text) from public, anon, authenticated;
revoke all on function public.consume_bootstrap_pairing(uuid, text, text) from public, anon, authenticated;
revoke all on function public.register_device_with_code(uuid, text, text, text, text, text, boolean) from public, anon, authenticated;
revoke all on function public.allow_admin_login(text) from public, anon, authenticated;
revoke all on function public.reset_admin_login_throttle(text) from public, anon, authenticated;
revoke all on function public.finish_driver_trip(uuid, smallint, text, text) from public, anon, authenticated;
revoke all on function public.admin_force_release_driver(uuid, smallint) from public, anon, authenticated;
revoke all on function public.admin_set_device_active(uuid, text, boolean) from public, anon, authenticated;
revoke all on function public.admin_reset_driver_sessions(uuid) from public, anon, authenticated;
revoke all on function public.consume_enrollment_code(uuid, text, text) from public, anon, authenticated;
grant execute on function public.group_business_day(uuid) to service_role;
grant execute on function public.expire_driver_leases(uuid) to service_role;
grant execute on function public.expire_all_driver_leases() to service_role;
grant execute on function public.claim_driver(uuid, smallint, text, text, integer) to service_role;
grant execute on function public.heartbeat_driver(uuid, smallint, text, text, integer) to service_role;
grant execute on function public.release_driver(uuid, smallint, text, text) to service_role;
grant execute on function public.sync_merge_document(uuid, text, jsonb, bigint, text, text) to service_role;
grant execute on function public.sync_pull_documents(uuid, text, text) to service_role;
grant execute on function public.sync_delete_trip_document(uuid, smallint, text, text) to service_role;
grant execute on function public.consume_bootstrap_pairing(uuid, text, text) to service_role;
grant execute on function public.register_device_with_code(uuid, text, text, text, text, text, boolean) to service_role;
grant execute on function public.allow_admin_login(text) to service_role;
grant execute on function public.reset_admin_login_throttle(text) to service_role;
grant execute on function public.finish_driver_trip(uuid, smallint, text, text) to service_role;
grant execute on function public.admin_force_release_driver(uuid, smallint) to service_role;
grant execute on function public.admin_set_device_active(uuid, text, boolean) to service_role;
grant execute on function public.admin_reset_driver_sessions(uuid) to service_role;
grant execute on function public.consume_enrollment_code(uuid, text, text) to service_role;

-- Supabase projects normally include pg_cron. If it is unavailable, the Edge Function
-- still expires leases on every status/claim/heartbeat request; enable pg_cron to get
-- a hard server-side 07:00 cleanup even when no phones are connected.
do $$
begin
    begin
        create extension if not exists pg_cron;
        if exists (select 1 from pg_namespace where nspname = 'cron') then
            execute $job$select cron.schedule('kveli-expire-driver-leases', '* * * * *', 'select public.expire_all_driver_leases();')$job$;
        end if;
    exception when others then
        raise notice 'pg_cron is not available; leases will be expired on the next server request: %', sqlerrm;
    end;
end;
$$;
