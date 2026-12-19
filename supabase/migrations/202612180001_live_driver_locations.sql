begin;

create table if not exists public.driver_locations (
  group_id uuid not null references public.driver_groups(id) on delete cascade,
  device_id text not null,
  driver_number smallint not null check (driver_number between 1 and 3),
  latitude double precision not null check (latitude between -90 and 90),
  longitude double precision not null check (longitude between -180 and 180),
  accuracy_m double precision not null default 0 check (accuracy_m between 0 and 1000),
  shift_day date not null,
  updated_at timestamptz not null default now(),
  primary key (group_id, device_id)
);

alter table public.driver_locations enable row level security;

create or replace function public.upsert_driver_location(
  p_group_id uuid,
  p_device_id text,
  p_lease_token_hash text,
  p_latitude double precision,
  p_longitude double precision,
  p_accuracy double precision default 0
) returns boolean
language plpgsql security definer set search_path = public as $$
declare v_driver smallint; v_day date;
begin
  v_day := public.group_business_day(p_group_id);
  select driver_number into v_driver from public.driver_leases
   where group_id=p_group_id and device_id=p_device_id
     and lease_token_hash=p_lease_token_hash and active=true
     and lease_until>now() and shift_day=v_day
   for update;
  if not found then return false; end if;
  insert into public.driver_locations(group_id,device_id,driver_number,latitude,longitude,accuracy_m,shift_day,updated_at)
  values(p_group_id,p_device_id,v_driver,p_latitude,p_longitude,least(greatest(coalesce(p_accuracy,0),0),1000),v_day,now())
  on conflict(group_id,device_id) do update set driver_number=excluded.driver_number,
    latitude=excluded.latitude, longitude=excluded.longitude, accuracy_m=excluded.accuracy_m,
    shift_day=excluded.shift_day, updated_at=now();
  return true;
end; $$;

create or replace function public.get_live_driver_locations(
  p_group_id uuid, p_device_id text, p_lease_token_hash text
) returns jsonb
language plpgsql security definer set search_path = public as $$
declare v_day date;
begin
  v_day := public.group_business_day(p_group_id);
  if not exists(select 1 from public.driver_leases where group_id=p_group_id
    and device_id=p_device_id and lease_token_hash=p_lease_token_hash
    and active=true and lease_until>now() and shift_day=v_day) then
    raise exception 'Нет действующего рабочего места';
  end if;
  return coalesce((select jsonb_agg(jsonb_build_object(
    'driver_number',l.driver_number,'display_name',d.display_name,
    'latitude',l.latitude,'longitude',l.longitude,'accuracy_m',l.accuracy_m,
    'updated_at',l.updated_at
  ) order by l.driver_number)
  from public.driver_locations l join public.devices d
    on d.group_id=l.group_id and d.device_id=l.device_id
  where l.group_id=p_group_id and l.shift_day=v_day
    and l.updated_at > now() - interval '3 minutes' and d.active=true), '[]'::jsonb);
end; $$;

revoke all on function public.upsert_driver_location(uuid,text,text,double precision,double precision,double precision) from public, anon, authenticated;
revoke all on function public.get_live_driver_locations(uuid,text,text) from public, anon, authenticated;
grant execute on function public.upsert_driver_location(uuid,text,text,double precision,double precision,double precision) to service_role;
grant execute on function public.get_live_driver_locations(uuid,text,text) to service_role;

commit;
