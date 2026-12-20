begin;

create or replace function public.sync_merge_employees_for_device(
    p_group_id uuid,
    p_device_id text,
    p_payload jsonb
)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
    v_current public.shared_documents%rowtype;
    v_next jsonb;
    v_reset_at bigint := 0;
    v_revision bigint;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));

    if not exists (
        select 1
          from public.devices
         where group_id = p_group_id
           and device_id = p_device_id
           and active = true
    ) then
        raise exception 'Устройство не авторизовано';
    end if;

    if p_payload is null or jsonb_typeof(p_payload) <> 'array' then
        raise exception 'База сотрудников должна быть массивом';
    end if;

    insert into public.shared_documents(group_id, document_key, payload, revision)
    values (p_group_id, 'employees', '[]'::jsonb, 0)
    on conflict (group_id, document_key) do nothing;

    select * into v_current
      from public.shared_documents
     where group_id = p_group_id
       and document_key = 'employees'
     for update;

    select coalesce(max(
        case
            when coalesce(item->>'_adminResetAt', '') ~ '^[0-9]+$'
                then (item->>'_adminResetAt')::bigint
            else 0
        end
    ), 0)
      into v_reset_at
      from jsonb_array_elements(coalesce(v_current.payload, '[]'::jsonb)) as current_rows(item)
     where item->>'key' = '__kveli_admin_reset__';

    with source_items as (
        select
            item,
            coalesce(
                item->>'key',
                lower(trim(coalesce(item->>'name', ''))) || '|' || lower(trim(coalesce(item->>'address', '')))
            ) as item_key,
            case
                when coalesce(item->>'addedAt', '') ~ '^[0-9]+$'
                    then (item->>'addedAt')::bigint
                else 0
            end as item_stamp
        from jsonb_array_elements(coalesce(v_current.payload, '[]'::jsonb) || p_payload) as source_rows(item)
        where coalesce(item->>'key', '') <> '__kveli_admin_reset__'
    ), eligible_items as (
        select *
          from source_items
         where item_key <> ''
           and coalesce(item->>'address', '') <> ''
           and (v_reset_at <= 0 or item_stamp > v_reset_at)
    ), latest_items as (
        select distinct on (item_key) item_key, item
          from eligible_items
         order by item_key, item_stamp desc
    )
    select coalesce(jsonb_agg(item order by item_key), '[]'::jsonb)
      into v_next
      from latest_items;

    if v_reset_at > 0 then
        v_next := v_next || jsonb_build_array(
            jsonb_build_object('key', '__kveli_admin_reset__', '_adminResetAt', v_reset_at)
        );
    end if;

    insert into public.shared_documents(
        group_id, document_key, payload, revision, updated_at, updated_by
    ) values (
        p_group_id, 'employees', v_next, 1, now(), p_device_id
    )
    on conflict (group_id, document_key) do update set
        payload = excluded.payload,
        revision = public.shared_documents.revision + 1,
        updated_at = now(),
        updated_by = p_device_id
    returning revision into v_revision;

    return jsonb_build_object('ok', true, 'revision', v_revision, 'payload', v_next);
end;
$$;

revoke all on function public.sync_merge_employees_for_device(uuid, text, jsonb) from public, anon, authenticated;
grant execute on function public.sync_merge_employees_for_device(uuid, text, jsonb) to service_role;
notify pgrst, 'reload schema';

commit;
