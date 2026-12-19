-- Remove stale live GPS points immediately when a developer forcibly ends
-- one driver session or resets all driver sessions. The shared delivery_board
-- document is intentionally preserved; only legacy per-driver trip documents
-- and live positions are removed.
begin;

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
       set active = false,
           lease_token_hash = null,
           lease_until = null
     where group_id = p_group_id
       and driver_number = p_driver_number;

    delete from public.shared_documents
     where group_id = p_group_id
       and document_key = 'trip:' || p_driver_number::text;

    delete from public.driver_locations
     where group_id = p_group_id
       and driver_number = p_driver_number;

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
       set active = false,
           lease_token_hash = null,
           lease_until = null
     where group_id = p_group_id;

    delete from public.shared_documents
     where group_id = p_group_id
       and document_key in ('trip:1', 'trip:2', 'trip:3');

    delete from public.driver_locations
     where group_id = p_group_id;

    return true;
end;
$$;

revoke all on function public.admin_force_release_driver(uuid, smallint) from public, anon, authenticated;
revoke all on function public.admin_reset_driver_sessions(uuid) from public, anon, authenticated;
grant execute on function public.admin_force_release_driver(uuid, smallint) to service_role;
grant execute on function public.admin_reset_driver_sessions(uuid) to service_role;

notify pgrst, 'reload schema';
commit;
