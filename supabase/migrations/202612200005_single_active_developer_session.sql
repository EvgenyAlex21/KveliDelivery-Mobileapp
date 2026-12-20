begin;

create or replace function public.admin_create_exclusive_session(
    p_token_hash text,
    p_device_id text,
    p_expires_at timestamptz
)
returns void
language plpgsql
security definer
set search_path = public, pg_temp
as $$
begin
    perform pg_advisory_xact_lock(174983, 52026);

    update public.admin_sessions
       set revoked_at = now()
     where revoked_at is null;

    insert into public.admin_sessions (token_hash, device_id, expires_at)
    values (p_token_hash, p_device_id, p_expires_at);
end;
$$;

revoke all on function public.admin_create_exclusive_session(text, text, timestamptz) from public, anon, authenticated;
grant execute on function public.admin_create_exclusive_session(text, text, timestamptz) to service_role;

notify pgrst, 'reload schema';
commit;
