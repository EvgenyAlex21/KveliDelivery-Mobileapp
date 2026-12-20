begin;

create or replace function public.developer_replace_delivery_list(
    p_group_id uuid,
    p_device_id text,
    p_admin_token_hash text,
    p_driver_number smallint,
    p_payload jsonb,
    p_content_hash text,
    p_expected_previous_hash text,
    p_board_payload jsonb
)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
    v_day date;
    v_head public.delivery_list_heads%rowtype;
    v_current public.shared_documents%rowtype;
    v_submission_id uuid;
    v_board_revision bigint;
    v_now_ms bigint;
    v_old_people jsonb := '[]'::jsonb;
    v_incoming_people jsonb;
    v_tombstones jsonb := '[]'::jsonb;
    v_final_tombstones jsonb := '[]'::jsonb;
    v_slot_mode text;
    v_admin_clear_at bigint := 0;
    v_previous_hash text;
    v_new_board jsonb;
begin
    v_day := public.group_business_day(p_group_id);
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    perform pg_advisory_xact_lock(hashtext(p_group_id::text || ':' || v_day::text));
    perform public.expire_driver_leases(p_group_id);

    if p_driver_number not between 1 and 3 then
        raise exception 'Некорректный номер водителя';
    end if;
    if p_payload is null or jsonb_typeof(p_payload) <> 'object'
       or p_board_payload is null or jsonb_typeof(p_board_payload) <> 'object' then
        raise exception 'Некорректные данные исходного списка';
    end if;
    if p_content_hash is null or length(p_content_hash) < 16 then
        raise exception 'Некорректная контрольная сумма списка';
    end if;
    if p_expected_previous_hash is null or length(p_expected_previous_hash) < 16 then
        raise exception 'Не передана версия исходного списка, на основе которой выполняется исправление';
    end if;
    if coalesce(p_payload->>'businessDay', '') <> v_day::text
       or coalesce(p_board_payload->>'businessDay', '') <> v_day::text then
        raise exception 'Нельзя исправлять список другого рабочего дня';
    end if;
    if coalesce(jsonb_typeof(p_board_payload->'people'), '') <> 'array' then
        raise exception 'Поле people должно быть массивом';
    end if;
    if p_board_payload ? 'tombstones'
       and coalesce(jsonb_typeof(p_board_payload->'tombstones'), '') <> 'array' then
        raise exception 'Поле tombstones должно быть массивом';
    end if;
    if p_board_payload ? 'slotMode'
       and p_board_payload->>'slotMode' not in ('AUTO', 'UNTIL_23', 'UNTIL_01') then
        raise exception 'Некорректный режим временных слотов';
    end if;
    if coalesce(p_board_payload->>'sourceText', '') is distinct from coalesce(p_payload->>'sourceText', '') then
        raise exception 'Исходный текст и исправленный список не совпадают';
    end if;
    if exists (
        select 1 from public.group_settings
         where group_id = p_group_id and shared_board_enabled = false
    ) then
        raise exception 'Исправление доступно только при включенном общем списке';
    end if;
    if not exists (
        select 1 from public.developer_device_registry
         where device_id = p_device_id
    ) then
        raise exception 'Устройство не зарегистрировано как устройство разработчика';
    end if;
    if not exists (
        select 1 from public.admin_sessions
         where token_hash = p_admin_token_hash
           and device_id = p_device_id
           and revoked_at is null
           and expires_at > now()
    ) then
        raise exception 'Сессия разработчика завершена';
    end if;
    if exists (
        select 1 from jsonb_array_elements(p_board_payload->'people') as p(item)
         where jsonb_typeof(item) <> 'object' or coalesce(nullif(item->>'id', ''), '') = ''
    ) then
        raise exception 'Каждая запись нового списка должна содержать id';
    end if;
    if exists (
        select 1 from jsonb_array_elements(coalesce(p_board_payload->'tombstones', '[]'::jsonb)) as t(item)
         where jsonb_typeof(item) <> 'object' or coalesce(nullif(item->>'id', ''), '') = ''
    ) then
        raise exception 'Каждая запись tombstones должна содержать id';
    end if;

    select * into v_head
      from public.delivery_list_heads
     where group_id = p_group_id and business_day = v_day
     for update;
    if not found then
        raise exception 'За текущий рабочий день еще нет принятого исходного списка';
    end if;
    v_previous_hash := v_head.accepted_hash;

    select * into v_current
      from public.shared_documents
     where group_id = p_group_id and document_key = 'delivery_board'
     for update;
    if not found or coalesce(v_current.payload->>'businessDay', '') <> v_day::text then
        raise exception 'Общий список не найден для текущего рабочего дня';
    end if;

    if v_head.accepted_hash = p_content_hash then
        return jsonb_build_object(
            'status', 'duplicate',
            'revision', v_head.revision,
            'board_revision', v_current.revision,
            'board_payload', v_current.payload,
            'previous_hash', v_previous_hash
        );
    end if;

    if v_head.accepted_hash <> p_expected_previous_hash then
        return jsonb_build_object(
            'status', 'conflict',
            'error', 'Исходный список уже исправлен другим водителем. Загружена актуальная версия.',
            'revision', v_head.revision,
            'board_revision', v_current.revision,
            'board_payload', v_current.payload,
            'accepted_hash', v_head.accepted_hash,
            'previous_hash', v_previous_hash
        );
    end if;

    v_incoming_people := p_board_payload->'people';
    v_old_people := coalesce(v_current.payload->'people', '[]'::jsonb);
    v_tombstones := coalesce(v_current.payload->'tombstones', '[]'::jsonb)
                    || coalesce(p_board_payload->'tombstones', '[]'::jsonb);
    v_now_ms := (extract(epoch from clock_timestamp()) * 1000)::bigint;
    v_admin_clear_at := case
        when coalesce(v_current.payload->>'adminClearAt', '') ~ '^[0-9]+$'
        then (v_current.payload->>'adminClearAt')::bigint else 0 end;

    select coalesce(jsonb_agg(jsonb_build_object(
            'id', old_row->>'id',
            'deletedAt', greatest(
                v_now_ms,
                case when coalesce(old_row->>'syncUpdatedAt', '') ~ '^[0-9]+$'
                     then (old_row->>'syncUpdatedAt')::bigint + 1 else 0 end
            )
        )), '[]'::jsonb)
      into v_final_tombstones
      from jsonb_array_elements(v_old_people) as old_rows(old_row)
     where coalesce(old_row->>'id', '') <> ''
       and not exists (
           select 1 from jsonb_array_elements(v_incoming_people) as new_rows(new_row)
            where new_row->>'id' = old_row->>'id'
       );
    v_tombstones := v_tombstones || v_final_tombstones;

    select coalesce(jsonb_agg(jsonb_build_object('id', merged.id, 'deletedAt', merged.deleted_at) order by merged.id), '[]'::jsonb)
      into v_final_tombstones
      from (
        select combined.id, max(combined.deleted_at) as deleted_at
          from (
            select tombstone->>'id' as id,
                   case when coalesce(tombstone->>'deletedAt', '') ~ '^[0-9]+$'
                        then (tombstone->>'deletedAt')::bigint else 0 end as deleted_at
              from jsonb_array_elements(v_tombstones) as tombstones(tombstone)
          ) as combined
         where coalesce(combined.id, '') <> ''
         group by combined.id
      ) as merged;

    v_slot_mode := coalesce(p_board_payload->>'slotMode', v_current.payload->>'slotMode', 'AUTO');
    if v_slot_mode not in ('AUTO', 'UNTIL_23', 'UNTIL_01') then
        raise exception 'Некорректный режим временных слотов';
    end if;
    v_new_board := jsonb_build_object(
        'active', true,
        'businessDay', v_day::text,
        'people', v_incoming_people,
        'tombstones', v_final_tombstones,
        'sourceText', coalesce(p_payload->>'sourceText', ''),
        'slotMode', v_slot_mode,
        'slotModeUpdatedAt', v_now_ms,
        'updatedAt', v_now_ms,
        'adminClearAt', v_admin_clear_at,
        'sourceRevision', v_head.revision + 1
    );

    insert into public.delivery_list_submissions(
        group_id, business_day, device_id, driver_number, content_hash, payload, status
    ) values (
        p_group_id, v_day, p_device_id, p_driver_number, p_content_hash, p_payload, 'accepted'
    ) returning id into v_submission_id;

    update public.delivery_list_submissions
       set status = 'superseded'
     where group_id = p_group_id and business_day = v_day
       and status in ('accepted', 'duplicate')
       and id <> v_submission_id;

    update public.delivery_list_heads
       set accepted_submission_id = v_submission_id,
           accepted_hash = p_content_hash,
           accepted_by_device = p_device_id,
           accepted_at = now(),
           revision = revision + 1
     where group_id = p_group_id and business_day = v_day
     returning revision into v_board_revision;

    update public.shared_documents
       set payload = v_new_board,
           revision = revision + 1,
           updated_at = now(),
           updated_by = p_device_id
     where group_id = p_group_id and document_key = 'delivery_board'
     returning revision into v_board_revision;

    delete from public.delivery_board_finishes
     where group_id = p_group_id and business_day = v_day;

    return jsonb_build_object(
        'status', 'accepted',
        'submission_id', v_submission_id,
        'revision', v_head.revision + 1,
        'board_revision', v_board_revision,
        'board_payload', v_new_board,
        'previous_hash', v_previous_hash
    );
end;
$$;

revoke all on function public.developer_replace_delivery_list(uuid, text, text, smallint, jsonb, text, text, jsonb) from public, anon, authenticated;
grant execute on function public.developer_replace_delivery_list(uuid, text, text, smallint, jsonb, text, text, jsonb) to service_role;

create or replace function public.developer_sync_shared_documents(
    p_group_id uuid,
    p_device_id text,
    p_admin_token_hash text,
    p_employees jsonb,
    p_stats jsonb
)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
    v_current public.shared_documents%rowtype;
    v_next jsonb;
    v_reset_at bigint;
    v_revision bigint;
    v_employee_revision bigint;
    v_stats_revision bigint;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));

    if not exists (
        select 1 from public.admin_sessions
         where token_hash = p_admin_token_hash
           and device_id = p_device_id
           and revoked_at is null
           and expires_at > now()
    ) then
        raise exception 'Сессия разработчика завершена';
    end if;
    if not exists (select 1 from public.developer_device_registry where device_id = p_device_id) then
        raise exception 'Устройство не зарегистрировано как устройство разработчика';
    end if;
    if exists (select 1 from public.group_settings where group_id = p_group_id and shared_board_enabled = false) then
        raise exception 'Общий список выключен';
    end if;
    if p_employees is null or jsonb_typeof(p_employees) <> 'array' or
       p_stats is null or jsonb_typeof(p_stats) <> 'array' then
        raise exception 'Общая база сотрудников и статистика должны быть массивами';
    end if;

    insert into public.shared_documents(group_id, document_key, payload, revision)
    values (p_group_id, 'employees', '[]'::jsonb, 0)
    on conflict (group_id, document_key) do nothing;
    select * into v_current from public.shared_documents
     where group_id = p_group_id and document_key = 'employees' for update;
    select coalesce(max(case when coalesce(item->>'_adminResetAt', '') ~ '^[0-9]+$'
        then (item->>'_adminResetAt')::bigint else 0 end), 0)
      into v_reset_at
      from jsonb_array_elements(coalesce(v_current.payload, '[]'::jsonb)) as rows(item)
     where item->>'key' = '__kveli_admin_reset__';
    with source_items as (
        select item,
            coalesce(item->>'key', lower(trim(coalesce(item->>'name',''))) || '|' || lower(trim(coalesce(item->>'address','')))) as item_key,
            case when coalesce(item->>'addedAt','') ~ '^[0-9]+$' then (item->>'addedAt')::bigint else 0 end as item_stamp
        from jsonb_array_elements(coalesce(v_current.payload, '[]'::jsonb) || p_employees) as source_rows(item)
        where coalesce(item->>'key','') <> '__kveli_admin_reset__'
    ), eligible as (
        select * from source_items
         where item_key <> '' and coalesce(item->>'address','') <> '' and (v_reset_at <= 0 or item_stamp > v_reset_at)
    ), latest as (
        select distinct on (item_key) item_key, item from eligible order by item_key, item_stamp desc
    )
    select coalesce(jsonb_agg(item order by item_key), '[]'::jsonb) into v_next from latest;
    if v_reset_at > 0 then
        v_next := v_next || jsonb_build_array(jsonb_build_object('key','__kveli_admin_reset__','_adminResetAt',v_reset_at));
    end if;
    insert into public.shared_documents(group_id, document_key, payload, revision, updated_at, updated_by)
    values (p_group_id, 'employees', v_next, 1, now(), p_device_id)
    on conflict (group_id, document_key) do update set
        payload = excluded.payload,
        revision = public.shared_documents.revision + 1,
        updated_at = now(), updated_by = p_device_id
    returning revision into v_employee_revision;

    insert into public.shared_documents(group_id, document_key, payload, revision)
    values (p_group_id, 'stats', '[]'::jsonb, 0)
    on conflict (group_id, document_key) do nothing;
    select * into v_current from public.shared_documents
     where group_id = p_group_id and document_key = 'stats' for update;
    select coalesce(max(case when coalesce(item->>'_adminResetAt', '') ~ '^[0-9]+$'
        then (item->>'_adminResetAt')::bigint else 0 end), 0)
      into v_reset_at
      from jsonb_array_elements(coalesce(v_current.payload, '[]'::jsonb)) as rows(item)
     where item->>'hash' = '__kveli_admin_reset__';
    with source_items as (
        select item,
            item->>'hash' as item_key,
            case when coalesce(item->>'updatedAt','') ~ '^[0-9]+$' then (item->>'updatedAt')::bigint
                 when coalesce(item->>'createdAt','') ~ '^[0-9]+$' then (item->>'createdAt')::bigint else 0 end as item_stamp,
            0 as source_order
        from jsonb_array_elements(coalesce(v_current.payload, '[]'::jsonb)) as current_rows(item)
        where item->>'hash' is distinct from '__kveli_admin_reset__'
        union all
        select item,
            item->>'hash' as item_key,
            case when coalesce(item->>'updatedAt','') ~ '^[0-9]+$' then (item->>'updatedAt')::bigint
                 when coalesce(item->>'createdAt','') ~ '^[0-9]+$' then (item->>'createdAt')::bigint else 0 end as item_stamp,
            1 as source_order
        from jsonb_array_elements(p_stats) as incoming_rows(item)
        where item->>'hash' is distinct from '__kveli_admin_reset__'
    ), eligible as (
        select * from source_items where coalesce(item_key,'') <> '' and (v_reset_at <= 0 or item_stamp > v_reset_at)
    ), latest as (
        select distinct on (item_key) item_key, item, item_stamp
        from eligible order by item_key, item_stamp desc, source_order desc
    )
    select coalesce(jsonb_agg(item order by item_stamp, item_key), '[]'::jsonb) into v_next from latest;
    if v_reset_at > 0 then
        v_next := jsonb_build_array(jsonb_build_object(
            'hash','__kveli_admin_reset__','_adminResetAt',v_reset_at,
            'createdAt',v_reset_at,'updatedAt',v_reset_at,'sharedBoardRecord',true
        )) || v_next;
    end if;
    insert into public.shared_documents(group_id, document_key, payload, revision, updated_at, updated_by)
    values (p_group_id, 'stats', v_next, 1, now(), p_device_id)
    on conflict (group_id, document_key) do update set
        payload = excluded.payload,
        revision = public.shared_documents.revision + 1,
        updated_at = now(), updated_by = p_device_id
    returning revision into v_stats_revision;

    return jsonb_build_object(
        'ok', true,
        'employees_revision', v_employee_revision,
        'stats_revision', v_stats_revision
    );
end;
$$;

revoke all on function public.developer_sync_shared_documents(uuid, text, text, jsonb, jsonb) from public, anon, authenticated;
grant execute on function public.developer_sync_shared_documents(uuid, text, text, jsonb, jsonb) to service_role;

do $$
begin
    if to_regprocedure('public.developer_merge_delivery_board_unchecked(uuid,jsonb)') is null then
        execute 'alter function public.developer_merge_delivery_board(uuid, jsonb) rename to developer_merge_delivery_board_unchecked';
    end if;
end;
$$;

create or replace function public.developer_merge_delivery_board(
    p_group_id uuid,
    p_payload jsonb
)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
    v_day date;
    v_current public.shared_documents%rowtype;
    v_current_source_revision bigint := 0;
    v_incoming_source_revision bigint := 0;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));
    v_day := public.group_business_day(p_group_id);
    select * into v_current from public.shared_documents
     where group_id = p_group_id and document_key = 'delivery_board' for update;
    if found and coalesce(v_current.payload->>'businessDay','') = v_day::text then
        v_current_source_revision := case
            when coalesce(v_current.payload->>'sourceRevision','') ~ '^[0-9]+$'
            then (v_current.payload->>'sourceRevision')::bigint else 0 end;
    end if;
    if p_payload is not null and jsonb_typeof(p_payload) = 'object' then
        v_incoming_source_revision := case
            when coalesce(p_payload->>'sourceRevision','') ~ '^[0-9]+$'
            then (p_payload->>'sourceRevision')::bigint else 0 end;
    end if;
    if v_incoming_source_revision <> v_current_source_revision then
        return jsonb_build_object(
            'ok', true, 'conflict', true, 'stale_source', true,
            'revision', coalesce(v_current.revision, 0), 'payload', v_current.payload
        );
    end if;
    return public.developer_merge_delivery_board_unchecked(p_group_id, p_payload);
end;
$$;
revoke all on function public.developer_merge_delivery_board_unchecked(uuid, jsonb) from public, anon, authenticated, service_role;
revoke all on function public.developer_merge_delivery_board(uuid, jsonb) from public, anon, authenticated;
grant execute on function public.developer_merge_delivery_board(uuid, jsonb) to service_role;

notify pgrst, 'reload schema';
commit;
