-- Atomic publication of the first shared board and optimistic locking for source corrections.
-- Apply once before deploying the matching driver-api Edge Function.
begin;

-- Keep first-writer election and publication under the same transaction. The exact
-- parsed people (including their generated IDs) are now stored with the accepted source.
create or replace function public.submit_delivery_list(
    p_group_id uuid,
    p_device_id text,
    p_lease_token_hash text,
    p_driver_number smallint,
    p_payload jsonb,
    p_content_hash text,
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
    v_board public.shared_documents%rowtype;
    v_submission_id uuid;
    v_status text;
    v_revision bigint;
    v_board_revision bigint := 0;
    v_board_payload jsonb;
    v_should_write_board boolean := false;
    v_now_ms bigint;
    v_old_people jsonb := '[]'::jsonb;
    v_old_tombstones jsonb := '[]'::jsonb;
    v_removed_tombstones jsonb := '[]'::jsonb;
    v_final_tombstones jsonb := '[]'::jsonb;
    v_admin_clear_at bigint := 0;
begin
    v_day := public.group_business_day(p_group_id);

    -- The same group lock is used by board mutations and source replacements.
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
    if coalesce(p_payload->>'businessDay', '') <> v_day::text
       or coalesce(p_board_payload->>'businessDay', '') <> v_day::text then
        raise exception 'Исходный список относится к другому рабочему дню';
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
        raise exception 'Исходный текст и опубликованный список не совпадает';
    end if;
    if exists (
        select 1 from jsonb_array_elements(p_board_payload->'people') as p(item)
         where jsonb_typeof(item) <> 'object' or coalesce(nullif(item->>'id', ''), '') = ''
    ) then
        raise exception 'Каждая запись people должна содержать id';
    end if;
    if exists (
        select 1 from jsonb_array_elements(coalesce(p_board_payload->'tombstones', '[]'::jsonb)) as t(item)
         where jsonb_typeof(item) <> 'object' or coalesce(nullif(item->>'id', ''), '') = ''
    ) then
        raise exception 'Каждая запись tombstones должна содержать id';
    end if;
    if exists (
        select 1 from public.group_settings
         where group_id = p_group_id and shared_board_enabled = false
    ) then
        raise exception 'Общий список выключен для этой группы';
    end if;
    if not exists (
        select 1 from public.devices
         where group_id = p_group_id and device_id = p_device_id and active = true
    ) then
        raise exception 'Устройство не авторизовано';
    end if;
    if not exists (
        select 1 from public.driver_leases
         where group_id = p_group_id
           and device_id = p_device_id
           and driver_number = p_driver_number
           and lease_token_hash = p_lease_token_hash
           and active = true
           and lease_until > now()
           and shift_day = v_day
    ) then
        raise exception 'Нет активного места';
    end if;

    select * into v_head
      from public.delivery_list_heads
     where group_id = p_group_id and business_day = v_day
     for update;

    if found then
        if v_head.accepted_hash <> p_content_hash then
            insert into public.delivery_list_submissions(
                group_id, business_day, device_id, driver_number, content_hash, payload, status
            ) values (
                p_group_id, v_day, p_device_id, p_driver_number, p_content_hash, p_payload, 'conflict'
            );
            select * into v_board
              from public.shared_documents
             where group_id = p_group_id and document_key = 'delivery_board';
            return jsonb_build_object(
                'status', 'conflict',
                'error', 'За сегодня уже принят другой исходный список. Общий список не изменен.',
                'revision', v_head.revision,
                'board_revision', coalesce(v_board.revision, 0),
                'board_payload', v_board.payload,
                'accepted_hash', v_head.accepted_hash
            );
        end if;

        v_status := 'duplicate';
        v_revision := v_head.revision;
        insert into public.delivery_list_submissions(
            group_id, business_day, device_id, driver_number, content_hash, payload, status
        ) values (
            p_group_id, v_day, p_device_id, p_driver_number, p_content_hash, p_payload, 'duplicate'
        ) returning id into v_submission_id;
    else
        v_status := 'accepted';
        insert into public.delivery_list_submissions(
            group_id, business_day, device_id, driver_number, content_hash, payload, status
        ) values (
            p_group_id, v_day, p_device_id, p_driver_number, p_content_hash, p_payload, 'accepted'
        ) returning id into v_submission_id;

        insert into public.delivery_list_heads(
            group_id, business_day, accepted_submission_id, accepted_hash, accepted_by_device
        ) values (
            p_group_id, v_day, v_submission_id, p_content_hash, p_device_id
        ) returning * into v_head;
        v_revision := v_head.revision;
    end if;

    select * into v_board
      from public.shared_documents
     where group_id = p_group_id and document_key = 'delivery_board'
     for update;

    -- The first accepted submission publishes immediately. A duplicate retry only
    -- initializes a missing board; otherwise it receives the already-published payload.
    v_should_write_board := v_status = 'accepted'
        or not found
        or coalesce(v_board.payload->>'businessDay', '') <> v_day::text;

    if v_should_write_board then
        if found and coalesce(v_board.payload->>'businessDay', '') = v_day::text then
            v_old_people := coalesce(v_board.payload->'people', '[]'::jsonb);
            v_old_tombstones := coalesce(v_board.payload->'tombstones', '[]'::jsonb);
            if coalesce(v_board.payload->>'adminClearAt', '') ~ '^[0-9]+$' then
                v_admin_clear_at := (v_board.payload->>'adminClearAt')::bigint;
            end if;
        end if;

        v_now_ms := (extract(epoch from clock_timestamp()) * 1000)::bigint;

        -- Tombstone any records from an unaccepted/stale board before replacing it.
        select coalesce(jsonb_agg(jsonb_build_object(
                'id', old_row->>'id',
                'deletedAt', greatest(
                    v_now_ms,
                    case when coalesce(old_row->>'syncUpdatedAt', '') ~ '^[0-9]+$'
                         then (old_row->>'syncUpdatedAt')::bigint + 1 else 0 end
                )
            )), '[]'::jsonb)
          into v_removed_tombstones
          from jsonb_array_elements(v_old_people) as old_rows(old_row)
         where coalesce(old_row->>'id', '') <> ''
           and not exists (
               select 1 from jsonb_array_elements(p_board_payload->'people') as new_rows(new_row)
                where new_row->>'id' = old_row->>'id'
           );

        select coalesce(jsonb_agg(jsonb_build_object('id', merged.id, 'deletedAt', merged.deleted_at) order by merged.id), '[]'::jsonb)
          into v_final_tombstones
          from (
            select combined.id, max(combined.deleted_at) as deleted_at
              from (
                select tombstone->>'id' as id,
                       case when coalesce(tombstone->>'deletedAt', '') ~ '^[0-9]+$'
                            then (tombstone->>'deletedAt')::bigint else 0 end as deleted_at
                  from jsonb_array_elements(
                      v_old_tombstones || coalesce(p_board_payload->'tombstones', '[]'::jsonb) || v_removed_tombstones
                  ) as tombstones(tombstone)
              ) as combined
             where coalesce(combined.id, '') <> ''
             group by combined.id
          ) as merged;

        v_board_payload := p_board_payload || jsonb_build_object(
            'active', true,
            'businessDay', v_day::text,
            'sourceText', coalesce(p_payload->>'sourceText', ''),
            'sourceRevision', v_revision,
            'updatedAt', greatest(case when coalesce(p_board_payload->>'updatedAt', '') ~ '^[0-9]+$' then (p_board_payload->>'updatedAt')::bigint else 0 end, v_now_ms),
            'adminClearAt', v_admin_clear_at,
            'tombstones', v_final_tombstones
        );

        insert into public.shared_documents(
            group_id, document_key, payload, revision, updated_at, updated_by
        ) values (
            p_group_id, 'delivery_board', v_board_payload,
            coalesce(v_board.revision, 0) + 1, now(), p_device_id
        )
        on conflict (group_id, document_key)
        do update set
            payload = excluded.payload,
            revision = public.shared_documents.revision + 1,
            updated_at = now(),
            updated_by = excluded.updated_by
        returning revision, payload into v_board_revision, v_board_payload;

        delete from public.delivery_board_finishes
         where group_id = p_group_id and business_day = v_day;
    else
        v_board_revision := v_board.revision;
        v_board_payload := v_board.payload;
    end if;

    return jsonb_build_object(
        'status', v_status,
        'submission_id', v_submission_id,
        'revision', v_revision,
        'board_revision', v_board_revision,
        'board_payload', v_board_payload,
        'accepted_by', v_head.accepted_by_device,
        'accepted_hash', v_head.accepted_hash
    );
end;
$$;

revoke all on function public.submit_delivery_list(uuid, text, text, smallint, jsonb, text) from public, anon, authenticated, service_role;
revoke all on function public.submit_delivery_list(uuid, text, text, smallint, jsonb, text, jsonb) from public, anon, authenticated;
grant execute on function public.submit_delivery_list(uuid, text, text, smallint, jsonb, text, jsonb) to service_role;

-- The correction request carries the exact content hash the editor originally loaded.
-- A stale editor is rejected and receives the authoritative server board.
create or replace function public.replace_delivery_list(
    p_group_id uuid,
    p_device_id text,
    p_lease_token_hash text,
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
        select 1 from public.devices
         where group_id = p_group_id and device_id = p_device_id and active = true
    ) then
        raise exception 'Устройство не авторизовано';
    end if;
    if not exists (
        select 1 from public.driver_leases
         where group_id = p_group_id
           and device_id = p_device_id
           and driver_number = p_driver_number
           and lease_token_hash = p_lease_token_hash
           and active = true
           and lease_until > now()
           and shift_day = v_day
    ) then
        raise exception 'Исправить общий список может только водитель с действующим рабочим местом';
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

    -- Idempotency: retrying the same accepted replacement must not reset checks again.
    if v_head.accepted_hash = p_content_hash then
        return jsonb_build_object(
            'status', 'duplicate',
            'revision', v_head.revision,
            'board_revision', v_current.revision,
            'board_payload', v_current.payload,
            'previous_hash', v_previous_hash
        );
    end if;

    -- Optimistic concurrency control: only the version the driver actually opened
    -- may be replaced. A second correction based on an older source is rejected.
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

    -- Tombstone every row removed by the replacement. This prevents an older phone
    -- snapshot from resurrecting an employee from the previous source list.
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

    -- Normalize tombstones by id, keeping the newest deletion timestamp.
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

    -- Replacing the list starts a new delivery pass; old finish votes must not close it.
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
revoke all on function public.replace_delivery_list(uuid, text, text, smallint, jsonb, text, jsonb) from public, anon, authenticated, service_role;
revoke all on function public.replace_delivery_list(uuid, text, text, smallint, jsonb, text, text, jsonb) from public, anon, authenticated;
grant execute on function public.replace_delivery_list(uuid, text, text, smallint, jsonb, text, text, jsonb) to service_role;

-- Wrap the existing merge function with a source-revision fence. Normal row edits
-- are merged only when the phone has the same accepted source revision as the server.
do $$
begin
    if to_regprocedure('public.sync_merge_delivery_board_unchecked(uuid,jsonb,text,text)') is null then
        execute 'alter function public.sync_merge_delivery_board(uuid, jsonb, text, text) rename to sync_merge_delivery_board_unchecked';
    end if;
end;
$$;

create or replace function public.sync_merge_delivery_board(
    p_group_id uuid,
    p_payload jsonb,
    p_device_id text,
    p_lease_token_hash text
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

    -- Validate the caller before a stale-revision response can include board data.
    if not exists (
        select 1 from public.devices
         where group_id = p_group_id and device_id = p_device_id and active = true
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
           and shift_day = v_day
    ) then
        raise exception 'Нет действующего рабочего места для синхронизации';
    end if;

    select * into v_current
      from public.shared_documents
     where group_id = p_group_id and document_key = 'delivery_board'
     for update;

    if found and coalesce(v_current.payload->>'businessDay', '') = v_day::text then
        v_current_source_revision := case
            when coalesce(v_current.payload->>'sourceRevision', '') ~ '^[0-9]+$'
            then (v_current.payload->>'sourceRevision')::bigint else 0 end;
    end if;
    if p_payload is not null and jsonb_typeof(p_payload) = 'object' then
        v_incoming_source_revision := case
            when coalesce(p_payload->>'sourceRevision', '') ~ '^[0-9]+$'
            then (p_payload->>'sourceRevision')::bigint else 0 end;
    end if;

    if v_incoming_source_revision <> v_current_source_revision then
        return jsonb_build_object(
            'ok', true,
            'conflict', true,
            'stale_source', true,
            'revision', coalesce(v_current.revision, 0),
            'payload', v_current.payload
        );
    end if;

    return public.sync_merge_delivery_board_unchecked(
        p_group_id, p_payload, p_device_id, p_lease_token_hash
    );
end;
$$;

revoke all on function public.sync_merge_delivery_board_unchecked(uuid, jsonb, text, text) from public, anon, authenticated, service_role;
revoke all on function public.sync_merge_delivery_board(uuid, jsonb, text, text) from public, anon, authenticated;
grant execute on function public.sync_merge_delivery_board(uuid, jsonb, text, text) to service_role;

notify pgrst, 'reload schema';
commit;
