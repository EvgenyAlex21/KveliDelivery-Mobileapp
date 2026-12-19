-- Kveli Delivery: shared/local board mode plus automatic board reset.
-- Safe to run once; CREATE IF NOT EXISTS / CREATE OR REPLACE make re-runs idempotent.
begin;

create table if not exists public.group_settings (
    group_id uuid primary key references public.driver_groups(id) on delete cascade,
    shared_board_enabled boolean not null default true,
    updated_at timestamptz not null default now()
);

insert into public.group_settings(group_id, shared_board_enabled)
select id, true from public.driver_groups
on conflict (group_id) do nothing;

create table if not exists public.delivery_board_finishes (
    group_id uuid not null references public.driver_groups(id) on delete cascade,
    business_day date not null,
    driver_number smallint not null check (driver_number between 1 and 3),
    finished_at timestamptz not null default now(),
    primary key (group_id, business_day, driver_number)
);

alter table public.group_settings enable row level security;
alter table public.delivery_board_finishes enable row level security;
revoke all on public.group_settings, public.delivery_board_finishes from anon, authenticated;
grant all on public.group_settings, public.delivery_board_finishes to service_role;

-- Change the group-wide switch. The shared board is retained while the switch is off,
-- so enabling it later resumes the last shared board; each phone uses its own local cache.
create or replace function public.admin_set_shared_board_enabled(
    p_group_id uuid,
    p_enabled boolean
)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
begin
    insert into public.group_settings(group_id, shared_board_enabled, updated_at)
    values (p_group_id, coalesce(p_enabled, true), now())
    on conflict (group_id) do update
       set shared_board_enabled = excluded.shared_board_enabled,
           updated_at = now();

    -- Finish votes from a previous mode must not count after the shared board is re-enabled.
    delete from public.delivery_board_finishes
     where group_id = p_group_id;
    return true;
end;
$$;

-- Called by driver-api and a one-minute pg_cron job. The business-day clock already
-- implements the group's 07:00 local boundary (Europe/Moscow for Kveli).
create or replace function public.maintain_delivery_board(p_group_id uuid)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
declare
    v_day date;
    v_current public.shared_documents%rowtype;
    v_reset_at bigint;
    v_was_reset boolean := false;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    v_day := public.group_business_day(p_group_id);
    v_reset_at := (extract(epoch from clock_timestamp()) * 1000)::bigint;

    select * into v_current
      from public.shared_documents
     where group_id = p_group_id and document_key = 'delivery_board'
     for update;

    if found and coalesce(v_current.payload->>'businessDay', '') <> v_day::text then
        update public.shared_documents
           set payload = jsonb_build_object(
                   'active', true,
                   'businessDay', v_day::text,
                   'people', '[]'::jsonb,
                   'tombstones', '[]'::jsonb,
                   'slotMode', 'AUTO',
                   'slotModeUpdatedAt', v_reset_at,
                   'updatedAt', v_reset_at,
                   'adminClearAt', v_reset_at,
                   'resetReason', 'business_day_boundary'
               ),
               revision = revision + 1,
               updated_at = now(),
               updated_by = 'system:07:00-reset'
         where group_id = p_group_id and document_key = 'delivery_board';
        v_was_reset := true;
    end if;

    delete from public.delivery_board_finishes
     where group_id = p_group_id and business_day <> v_day;
    delete from public.driver_locations
     where group_id = p_group_id and recorded_at < now() - interval '24 hours';
    return v_was_reset;
end;
$$;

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
        v_count := v_count + 1;
    end loop;
    return v_count;
end;
$$;

-- Manual board clearing must also reset the three-driver completion cycle.
create or replace function public.admin_clear_delivery_board(p_group_id uuid)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
    v_day date;
    v_now_ms bigint;
    v_revision bigint;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    v_day := public.group_business_day(p_group_id);
    v_now_ms := (extract(epoch from clock_timestamp()) * 1000)::bigint;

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
            'slotModeUpdatedAt', v_now_ms,
            'updatedAt', v_now_ms,
            'adminClearAt', v_now_ms,
            'resetReason', 'developer_clear'
        ),
        1,
        now(),
        'developer:clear'
    )
    on conflict (group_id, document_key) do update
       set payload = excluded.payload,
           revision = public.shared_documents.revision + 1,
           updated_at = now(),
           updated_by = 'developer:clear'
    returning revision into v_revision;

    delete from public.delivery_list_heads
     where group_id = p_group_id and business_day = v_day;
    delete from public.delivery_list_submissions
     where group_id = p_group_id and business_day = v_day;
    delete from public.delivery_board_finishes
     where group_id = p_group_id and business_day = v_day;
    delete from public.shared_documents
     where group_id = p_group_id and document_key in ('trip:1', 'trip:2', 'trip:3');

    return jsonb_build_object('ok', true, 'revision', v_revision, 'business_day', v_day::text);
end;
$$;

-- A board is wiped only after each of the three driver slots has explicitly finished.
-- The update and three finish marks are serialized by the group advisory lock.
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

                -- Allow a new list/run later the same working day and start a fresh
                -- three-driver finish cycle. Keep old rows only in historical audit data.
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

revoke all on function public.admin_set_shared_board_enabled(uuid, boolean) from public, anon, authenticated;
revoke all on function public.admin_clear_delivery_board(uuid) from public, anon, authenticated;
revoke all on function public.maintain_delivery_board(uuid) from public, anon, authenticated;
revoke all on function public.maintain_all_delivery_boards() from public, anon, authenticated;
revoke all on function public.finish_driver_trip(uuid, smallint, text, text) from public, anon, authenticated;
grant execute on function public.admin_set_shared_board_enabled(uuid, boolean) to service_role;
grant execute on function public.admin_clear_delivery_board(uuid) to service_role;
grant execute on function public.maintain_delivery_board(uuid) to service_role;
grant execute on function public.maintain_all_delivery_boards() to service_role;
grant execute on function public.finish_driver_trip(uuid, smallint, text, text) to service_role;

-- Keep an active minute-level maintenance job. The RPC compares the current local
-- business day, so the actual reset occurs on the first run after 07:00 group time.
do $$
declare
    v_job_id bigint;
begin
    if to_regclass('cron.job') is not null then
        select jobid into v_job_id from cron.job where jobname = 'kveli-maintain-delivery-board' limit 1;
        if v_job_id is not null then perform cron.unschedule(v_job_id); end if;
        perform cron.schedule(
            'kveli-maintain-delivery-board',
            '* * * * *',
            'select public.maintain_all_delivery_boards();'
        );
    end if;
exception when others then
    raise notice 'Could not schedule kveli-maintain-delivery-board; it will still run on driver-api requests: %', sqlerrm;
end $$;

notify pgrst, 'reload schema';
commit;
