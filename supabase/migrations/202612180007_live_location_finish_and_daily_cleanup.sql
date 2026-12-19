-- Remove live GPS immediately when a driver finishes/releases and purge all points
-- from previous 07:00-based business days. The Edge Function also deletes the
-- finishing device's row synchronously; this RPC is the daily safety net.
begin;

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
  delete from public.driver_locations
   where group_id = p_group_id and recorded_at < v_cutoff;
  get diagnostics v_deleted = row_count;
  return v_deleted;
end;
$$;

revoke all on function public.clear_expired_driver_locations(uuid) from public, anon, authenticated;
grant execute on function public.clear_expired_driver_locations(uuid) to service_role;

-- Keep the existing one-minute maintenance job useful even when no driver opens
-- the app around 07:00: reset the board and purge previous-day GPS for every group.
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

revoke all on function public.maintain_all_delivery_boards() from public, anon, authenticated;
grant execute on function public.maintain_all_delivery_boards() to service_role;
commit;
