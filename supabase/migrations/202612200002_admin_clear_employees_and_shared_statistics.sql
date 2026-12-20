begin;

create or replace function public.filter_shared_document_reset_rows()
returns trigger
language plpgsql
set search_path = public
as $$
declare
    v_reset_at bigint := 0;
    v_filtered jsonb;
begin
    if new.document_key = 'employees' and jsonb_typeof(new.payload) = 'array' then
        if tg_op = 'UPDATE' and jsonb_typeof(old.payload) = 'array' then
            select coalesce(max(case
                when coalesce(item->>'_adminResetAt', '') ~ '^[0-9]+$'
                then (item->>'_adminResetAt')::bigint else 0 end), 0)
              into v_reset_at
              from jsonb_array_elements(old.payload) as rows(item)
             where item->>'key' = '__kveli_admin_reset__';
        end if;
        select greatest(v_reset_at, coalesce(max(case
            when coalesce(item->>'_adminResetAt', '') ~ '^[0-9]+$'
            then (item->>'_adminResetAt')::bigint else 0 end), 0))
          into v_reset_at
          from jsonb_array_elements(new.payload) as rows(item)
         where item->>'key' = '__kveli_admin_reset__';

        if v_reset_at > 0 then
            select coalesce(jsonb_agg(item), '[]'::jsonb)
              into v_filtered
              from jsonb_array_elements(new.payload) as rows(item)
             where item->>'key' is distinct from '__kveli_admin_reset__'
               and case when coalesce(item->>'addedAt', '') ~ '^[0-9]+$'
                        then (item->>'addedAt')::bigint else 0 end > v_reset_at;
            new.payload := jsonb_build_array(jsonb_build_object(
                'key', '__kveli_admin_reset__',
                '_adminResetAt', v_reset_at
            )) || v_filtered;
        end if;
    elsif new.document_key = 'stats' and jsonb_typeof(new.payload) = 'array' then
        if tg_op = 'UPDATE' and jsonb_typeof(old.payload) = 'array' then
            select coalesce(max(case
                when coalesce(item->>'_adminResetAt', '') ~ '^[0-9]+$'
                then (item->>'_adminResetAt')::bigint else 0 end), 0)
              into v_reset_at
              from jsonb_array_elements(old.payload) as rows(item)
             where item->>'hash' = '__kveli_admin_reset__';
        end if;
        select greatest(v_reset_at, coalesce(max(case
            when coalesce(item->>'_adminResetAt', '') ~ '^[0-9]+$'
            then (item->>'_adminResetAt')::bigint else 0 end), 0))
          into v_reset_at
          from jsonb_array_elements(new.payload) as rows(item)
         where item->>'hash' = '__kveli_admin_reset__';

        if v_reset_at > 0 then
            select coalesce(jsonb_agg(item), '[]'::jsonb)
              into v_filtered
              from jsonb_array_elements(new.payload) as rows(item)
             where item->>'hash' is distinct from '__kveli_admin_reset__'
               and case
                    when coalesce(item->>'updatedAt', '') ~ '^[0-9]+$' then (item->>'updatedAt')::bigint
                    when coalesce(item->>'createdAt', '') ~ '^[0-9]+$' then (item->>'createdAt')::bigint
                    else 0
                   end > v_reset_at;
            new.payload := jsonb_build_array(jsonb_build_object(
                'hash', '__kveli_admin_reset__',
                '_adminResetAt', v_reset_at,
                'createdAt', v_reset_at,
                'updatedAt', v_reset_at,
                'sharedBoardRecord', true
            )) || v_filtered;
        end if;
    end if;
    return new;
end;
$$;

drop trigger if exists shared_documents_reset_markers on public.shared_documents;
create trigger shared_documents_reset_markers
before insert or update of payload on public.shared_documents
for each row execute function public.filter_shared_document_reset_rows();

create or replace function public.admin_clear_shared_data(
    p_group_id uuid,
    p_document_key text
)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
    v_reset_at bigint;
    v_revision bigint;
    v_payload jsonb;
begin
    if p_document_key not in ('employees', 'stats') then
        raise exception 'Недопустимый тип данных для очистки';
    end if;
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    v_reset_at := (extract(epoch from clock_timestamp()) * 1000)::bigint;
    if p_document_key = 'employees' then
        v_payload := jsonb_build_array(jsonb_build_object(
            'key', '__kveli_admin_reset__',
            '_adminResetAt', v_reset_at
        ));
    else
        v_payload := jsonb_build_array(jsonb_build_object(
            'hash', '__kveli_admin_reset__',
            '_adminResetAt', v_reset_at,
            'createdAt', v_reset_at,
            'updatedAt', v_reset_at,
            'sharedBoardRecord', true
        ));
    end if;

    insert into public.shared_documents(group_id, document_key, payload, revision, updated_at, updated_by)
    values (p_group_id, p_document_key, v_payload, 1, now(), 'developer:clear-data')
    on conflict (group_id, document_key) do update
       set payload = excluded.payload,
           revision = public.shared_documents.revision + 1,
           updated_at = now(),
           updated_by = 'developer:clear-data'
    returning revision into v_revision;

    return jsonb_build_object(
        'document_key', p_document_key,
        'reset_at', v_reset_at,
        'revision', v_revision
    );
end;
$$;

revoke all on function public.admin_clear_shared_data(uuid, text) from public, anon, authenticated;
grant execute on function public.admin_clear_shared_data(uuid, text) to service_role;

notify pgrst, 'reload schema';
commit;
