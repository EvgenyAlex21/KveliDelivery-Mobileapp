begin;

alter table public.admin_sessions
    add column if not exists device_id text;

create table if not exists public.developer_device_registry (
    device_id text primary key,
    first_authenticated_at timestamptz not null default now(),
    last_authenticated_at timestamptz not null default now()
);

alter table public.developer_device_registry enable row level security;
revoke all on table public.developer_device_registry from public, anon, authenticated;
grant all on table public.developer_device_registry to service_role;

create index if not exists admin_sessions_device_id_idx
    on public.admin_sessions(device_id);

update public.admin_sessions
   set revoked_at = now()
 where revoked_at is null;

notify pgrst, 'reload schema';
commit;
