-- Kveli Delivery repair: publish board pull RPC and permanent device removal.
-- Run once in Supabase SQL Editor. Safe to re-run.
begin;

create or replace function public.sync_pull_delivery_board(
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
    v_has_board boolean;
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
        raise exception 'Для доступа к общему списку сначала займите свободное место водителя';
    end if;

    select exists (
        select 1 from public.shared_documents
         where group_id = p_group_id and document_key = 'delivery_board'
    ) into v_has_board;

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
    where group_id = p_group_id
      and (
          document_key = 'delivery_board'
          or (not v_has_board and document_key in ('trip:1', 'trip:2', 'trip:3'))
      );

    return v_documents;
end;
$$;


create or replace function public.admin_delete_device(p_group_id uuid, p_device_id text)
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

  -- Release any active work lease before deleting the registration.
  update public.driver_leases
     set active = false, device_id = null, lease_token_hash = null,
         lease_until = null, last_heartbeat_at = now()
   where group_id = p_group_id and device_id = p_device_id;

  -- Location rows have no FK to devices, so remove them explicitly.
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

revoke all on function public.sync_pull_delivery_board(uuid, text, text) from public, anon, authenticated;
grant execute on function public.sync_pull_delivery_board(uuid, text, text) to service_role;
revoke all on function public.admin_delete_device(uuid, text) from public, anon, authenticated;
grant execute on function public.admin_delete_device(uuid, text) to service_role;

-- Refresh PostgREST's schema cache so the new RPC is visible immediately.
notify pgrst, 'reload schema';
commit;
