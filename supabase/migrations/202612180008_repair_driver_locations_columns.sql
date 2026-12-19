-- Bring both historical driver_locations layouts to one compatible schema.
-- 202612180001 created shift_day/updated_at; later migrations added recorded_at,
-- bearing and speed_mps with CREATE TABLE IF NOT EXISTS (which does not alter an
-- already-existing table). This migration is safe to run more than once.
begin;

alter table public.driver_locations
    add column if not exists bearing double precision;

alter table public.driver_locations
    add column if not exists speed_mps double precision;

alter table public.driver_locations
    add column if not exists recorded_at timestamptz;

do $$
begin
    -- Preserve the old day marker for compatibility with the legacy RPC, but make
    -- it nullable because the new location upsert writes recorded_at instead.
    if exists (
        select 1 from information_schema.columns
         where table_schema = 'public'
           and table_name = 'driver_locations'
           and column_name = 'shift_day'
    ) then
        execute 'alter table public.driver_locations alter column shift_day drop not null';
    end if;

    -- Copy the most reliable historical timestamp into the canonical column.
    if exists (
        select 1 from information_schema.columns
         where table_schema = 'public'
           and table_name = 'driver_locations'
           and column_name = 'updated_at'
    ) then
        execute 'update public.driver_locations set recorded_at = coalesce(recorded_at, updated_at, now()) where recorded_at is null';
    else
        execute 'update public.driver_locations set recorded_at = coalesce(recorded_at, now()) where recorded_at is null';
    end if;
end;
$$;

alter table public.driver_locations
    alter column recorded_at set default now();

update public.driver_locations
   set recorded_at = now()
 where recorded_at is null;

alter table public.driver_locations
    alter column recorded_at set not null;

create index if not exists driver_locations_day_idx
    on public.driver_locations(group_id, recorded_at desc);

commit;
