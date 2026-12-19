-- Kveli Delivery: only return live GPS points for currently active driver sessions.
-- This prevents stale markers after a single driver finishes or is force-released.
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

    if not exists (
        select 1 from public.devices
        where group_id = p_group_id
          and device_id = p_device_id
          and active = true
    ) then
        raise exception 'Устройство не авторизовано';
    end if;

    if not exists (
        select 1 from public.driver_leases
        where group_id = p_group_id
          and device_id = p_device_id
          and lease_token_hash = p_lease_token_hash
          and active = true
          and lease_until > now()
          and shift_day = public.group_business_day(p_group_id)
    ) then
        raise exception 'Нет активного места';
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
          on d.group_id = l.group_id and d.device_id = l.device_id and d.active = true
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

revoke all on function public.pull_driver_locations(uuid, text, text) from public, anon, authenticated;
grant execute on function public.pull_driver_locations(uuid, text, text) to service_role;

notify pgrst, 'reload schema';
commit;
