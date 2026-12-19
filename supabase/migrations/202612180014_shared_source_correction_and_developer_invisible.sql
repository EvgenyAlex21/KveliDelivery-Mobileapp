-- Kveli Delivery: developer invisible access and safe correction of a shared source list.
-- Apply once in Supabase SQL Editor. Does not alter finish_driver_trip or the local mode.
begin;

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
    v_current public.shared_documents%rowtype;
    v_day date;
    v_lease_driver smallint;
    v_old_people jsonb := '[]'::jsonb;
    v_old_tombstones jsonb := '[]'::jsonb;
    v_incoming_people jsonb;
    v_incoming_tombstones jsonb;
    v_people jsonb;
    v_tombstones jsonb;
    v_next jsonb;
    v_revision bigint;
    v_updated_at bigint;
    v_slot_mode text;
    v_slot_mode_updated_at bigint;
    v_admin_clear_at bigint := 0;
    v_incoming_admin_clear_at bigint := 0;
    v_source_text text := '';
    v_source_revision bigint := 0;
    v_current_source_revision bigint := 0;
    v_incoming_source_revision bigint := 0;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));

    if p_payload is null or jsonb_typeof(p_payload) <> 'object' then
        raise exception 'Некорректный документ общего списка';
    end if;
    if coalesce(jsonb_typeof(p_payload->'people'), '') <> 'array' then
        raise exception 'Поле people должно быть массивом';
    end if;
    if p_payload ? 'slotMode'
       and p_payload->>'slotMode' not in ('AUTO', 'UNTIL_23', 'UNTIL_01') then
        raise exception 'Некорректный режим временных слотов';
    end if;
    if p_payload ? 'tombstones' and coalesce(jsonb_typeof(p_payload->'tombstones'), '') <> 'array' then
        raise exception 'Поле tombstones должно быть массивом';
    end if;

    v_day := public.group_business_day(p_group_id);
    if coalesce(p_payload->>'businessDay', '') <> v_day::text then
        raise exception 'Документ общего списка относится к другому рабочему дню';
    end if;

    if not exists (
        select 1 from public.devices
         where group_id = p_group_id and device_id = p_device_id and active = true
    ) then
        raise exception 'Устройство не авторизовано';
    end if;

    -- Any trusted device holding one of the three active driver leases may update the
    -- shared board. Individual people remain separated by assignedDriver in the payload.
    select driver_number into v_lease_driver
      from public.driver_leases
     where group_id = p_group_id
       and device_id = p_device_id
       and lease_token_hash = p_lease_token_hash
       and active = true
       and lease_until > now()
       and shift_day = v_day
     for update;
    if not found then
        raise exception 'Нет действующего рабочего места для синхронизации';
    end if;

    if exists (
        select 1
          from jsonb_array_elements(p_payload->'people') as p(item)
         where jsonb_typeof(item) <> 'object'
            or coalesce(nullif(item->>'id', ''), '') = ''
    ) then
        raise exception 'Каждая запись people должна содержать id';
    end if;
    if exists (
        select 1
          from jsonb_array_elements(coalesce(p_payload->'tombstones', '[]'::jsonb)) as t(item)
         where jsonb_typeof(item) <> 'object'
            or coalesce(nullif(item->>'id', ''), '') = ''
    ) then
        raise exception 'Каждая запись tombstones должна содержать id';
    end if;

    insert into public.shared_documents(group_id, document_key, payload, revision)
    values (
        p_group_id,
        'delivery_board',
        jsonb_build_object('active', true, 'businessDay', v_day::text, 'people', '[]'::jsonb, 'tombstones', '[]'::jsonb, 'updatedAt', 0),
        0
    )
    on conflict (group_id, document_key) do nothing;

    select * into v_current
      from public.shared_documents
     where group_id = p_group_id and document_key = 'delivery_board'
     for update;

    -- An administrator's clear operation is a durable reset marker. A phone that
    -- has not received the empty revision yet may still try to upload its cached
    -- pre-reset list. Reject that stale payload and return the authoritative empty
    -- board so the client can replace its local cache instead of resurrecting data.
    if coalesce(v_current.payload->>'businessDay', '') = v_day::text
       and coalesce(v_current.payload->>'adminClearAt', '') ~ '^[0-9]+$' then
        v_admin_clear_at := (v_current.payload->>'adminClearAt')::bigint;
    end if;
    if coalesce(p_payload->>'adminClearAt', '') ~ '^[0-9]+$' then
        v_incoming_admin_clear_at := (p_payload->>'adminClearAt')::bigint;
    end if;
    if v_admin_clear_at > 0 and v_incoming_admin_clear_at < v_admin_clear_at then
        return jsonb_build_object(
            'ok', true,
            'conflict', true,
            'reset', true,
            'revision', v_current.revision,
            'payload', v_current.payload
        );
    end if;

    -- Never bring yesterday's board into the new 07:00 business day.
    if coalesce(v_current.payload->>'businessDay', '') = v_day::text then
        v_old_people := coalesce(v_current.payload->'people', '[]'::jsonb);
        v_old_tombstones := coalesce(v_current.payload->'tombstones', '[]'::jsonb);
    end if;
    v_incoming_people := p_payload->'people';
    v_incoming_tombstones := coalesce(p_payload->'tombstones', '[]'::jsonb);

    -- Merge rows by stable person id. A later per-person syncUpdatedAt wins;
    -- on an exact timestamp tie, the incoming change wins deterministically.
    select coalesce(jsonb_agg(chosen.item order by
        case when coalesce(chosen.item->>'orderIndex', '') ~ '^-?[0-9]+$' then (chosen.item->>'orderIndex')::integer else 0 end, chosen.id), '[]'::jsonb)
      into v_people
      from (
        select distinct on (candidate.id) candidate.id, candidate.item, candidate.stamp
          from (
            select
                item->>'id' as id,
                item,
                case when coalesce(item->>'syncUpdatedAt', '') ~ '^[0-9]+$'
                     then (item->>'syncUpdatedAt')::bigint
                     else 0 end as stamp,
                0 as source_order
              from jsonb_array_elements(v_old_people) as old_rows(item)
            union all
            select
                item->>'id' as id,
                item,
                case when coalesce(item->>'syncUpdatedAt', '') ~ '^[0-9]+$'
                     then (item->>'syncUpdatedAt')::bigint
                     else case when coalesce(p_payload->>'updatedAt', '') ~ '^[0-9]+$'
                               then (p_payload->>'updatedAt')::bigint else 0 end end as stamp,
                1 as source_order
              from jsonb_array_elements(v_incoming_people) as new_rows(item)
          ) as candidate
         where candidate.id is not null and candidate.id <> ''
         order by candidate.id, candidate.stamp desc, candidate.source_order desc
      ) as chosen
     where not exists (
        select 1
          from (
            select tombstone->>'id' as id,
                   case when coalesce(tombstone->>'deletedAt', '') ~ '^[0-9]+$'
                        then (tombstone->>'deletedAt')::bigint else 0 end as deleted_at
              from jsonb_array_elements(v_old_tombstones || v_incoming_tombstones) as tombstones(tombstone)
          ) as deleted
         where deleted.id = chosen.id and deleted.deleted_at >= chosen.stamp
     );

    -- Keep tombstones so a deleted person cannot reappear when an older phone reconnects.
    select coalesce(jsonb_agg(jsonb_build_object('id', merged.id, 'deletedAt', merged.deleted_at) order by merged.id), '[]'::jsonb)
      into v_tombstones
      from (
        select combined.id, max(combined.deleted_at) as deleted_at
          from (
            select tombstone->>'id' as id,
                   case when coalesce(tombstone->>'deletedAt', '') ~ '^[0-9]+$'
                        then (tombstone->>'deletedAt')::bigint else 0 end as deleted_at
              from jsonb_array_elements(v_old_tombstones || v_incoming_tombstones) as tombstones(tombstone)
          ) as combined
         where combined.id is not null and combined.id <> ''
         group by combined.id
      ) as merged;

    v_updated_at := greatest(
        case when coalesce(v_current.payload->>'updatedAt', '') ~ '^[0-9]+$'
             and coalesce(v_current.payload->>'businessDay', '') = v_day::text
             then (v_current.payload->>'updatedAt')::bigint else 0 end,
        case when coalesce(p_payload->>'updatedAt', '') ~ '^[0-9]+$'
             then (p_payload->>'updatedAt')::bigint else 0 end,
        (extract(epoch from now()) * 1000)::bigint
    );

    v_slot_mode_updated_at := greatest(
        case when coalesce(v_current.payload->>'businessDay', '') = v_day::text
                   and coalesce(v_current.payload->>'slotModeUpdatedAt', '') ~ '^[0-9]+$'
             then (v_current.payload->>'slotModeUpdatedAt')::bigint else 0 end,
        case when coalesce(p_payload->>'slotModeUpdatedAt', '') ~ '^[0-9]+$'
             then (p_payload->>'slotModeUpdatedAt')::bigint else 0 end
    );

    if (case when coalesce(p_payload->>'slotModeUpdatedAt', '') ~ '^[0-9]+$'
             then (p_payload->>'slotModeUpdatedAt')::bigint
             else 0 end)
       >= (case when coalesce(v_current.payload->>'businessDay', '') = v_day::text
                     and coalesce(v_current.payload->>'slotModeUpdatedAt', '') ~ '^[0-9]+$'
                then (v_current.payload->>'slotModeUpdatedAt')::bigint
                else 0 end) then
        v_slot_mode := coalesce(p_payload->>'slotMode', 'AUTO');
    else
        v_slot_mode := coalesce(v_current.payload->>'slotMode', 'AUTO');
    end if;

    v_current_source_revision := case
        when coalesce(v_current.payload->>'businessDay', '') = v_day::text
         and coalesce(v_current.payload->>'sourceRevision', '') ~ '^[0-9]+$'
        then (v_current.payload->>'sourceRevision')::bigint else 0 end;
    v_incoming_source_revision := case
        when coalesce(p_payload->>'sourceRevision', '') ~ '^[0-9]+$'
        then (p_payload->>'sourceRevision')::bigint else 0 end;
    v_source_revision := greatest(v_current_source_revision, v_incoming_source_revision);
    if v_incoming_source_revision >= v_current_source_revision
       and coalesce(p_payload->>'sourceText', '') <> '' then
        v_source_text := p_payload->>'sourceText';
    else
        v_source_text := coalesce(v_current.payload->>'sourceText', p_payload->>'sourceText', '');
    end if;

    v_next := jsonb_build_object(
        'active', true,
        'businessDay', v_day::text,
        'people', v_people,
        'tombstones', v_tombstones,
        'sourceText', v_source_text,
        'sourceRevision', v_source_revision,
        'slotMode', v_slot_mode,
        'slotModeUpdatedAt', v_slot_mode_updated_at,
        'updatedAt', v_updated_at,
        'adminClearAt', v_admin_clear_at
    );

    v_revision := v_current.revision + 1;
    update public.shared_documents
       set payload = v_next,
           revision = v_revision,
           updated_at = now(),
           updated_by = p_device_id
     where group_id = p_group_id and document_key = 'delivery_board';

    return jsonb_build_object('ok', true, 'conflict', false, 'revision', v_revision, 'payload', v_next);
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
    v_current public.shared_documents%rowtype;
    v_day date;
    v_old_people jsonb := '[]'::jsonb;
    v_old_tombstones jsonb := '[]'::jsonb;
    v_incoming_people jsonb;
    v_incoming_tombstones jsonb;
    v_people jsonb;
    v_tombstones jsonb;
    v_next jsonb;
    v_revision bigint;
    v_updated_at bigint;
    v_slot_mode text;
    v_slot_mode_updated_at bigint;
    v_admin_clear_at bigint := 0;
    v_incoming_admin_clear_at bigint := 0;
    v_source_text text := '';
    v_source_revision bigint := 0;
    v_current_source_revision bigint := 0;
    v_incoming_source_revision bigint := 0;
begin
    perform pg_advisory_xact_lock(hashtext(p_group_id::text));

    if p_payload is null or jsonb_typeof(p_payload) <> 'object' then
        raise exception 'Некорректный документ общего списка';
    end if;
    if coalesce(jsonb_typeof(p_payload->'people'), '') <> 'array' then
        raise exception 'Поле people должно быть массивом';
    end if;
    if p_payload ? 'slotMode'
       and p_payload->>'slotMode' not in ('AUTO', 'UNTIL_23', 'UNTIL_01') then
        raise exception 'Некорректный режим временных слотов';
    end if;
    if p_payload ? 'tombstones' and coalesce(jsonb_typeof(p_payload->'tombstones'), '') <> 'array' then
        raise exception 'Поле tombstones должно быть массивом';
    end if;

    v_day := public.group_business_day(p_group_id);
    if coalesce(p_payload->>'businessDay', '') <> v_day::text then
        raise exception 'Документ общего списка относится к другому рабочему дню';
    end if;

    -- Service-role only. developer-api validates the live admin session before calling.
    if not exists (
        select 1 from public.group_settings
         where group_id = p_group_id and shared_board_enabled = true
    ) then
        raise exception 'Инвиз доступен только при включенном общем списке';
    end if;

    if exists (
        select 1
          from jsonb_array_elements(p_payload->'people') as p(item)
         where jsonb_typeof(item) <> 'object'
            or coalesce(nullif(item->>'id', ''), '') = ''
    ) then
        raise exception 'Каждая запись people должна содержать id';
    end if;
    if exists (
        select 1
          from jsonb_array_elements(coalesce(p_payload->'tombstones', '[]'::jsonb)) as t(item)
         where jsonb_typeof(item) <> 'object'
            or coalesce(nullif(item->>'id', ''), '') = ''
    ) then
        raise exception 'Каждая запись tombstones должна содержать id';
    end if;

    insert into public.shared_documents(group_id, document_key, payload, revision)
    values (
        p_group_id,
        'delivery_board',
        jsonb_build_object('active', true, 'businessDay', v_day::text, 'people', '[]'::jsonb, 'tombstones', '[]'::jsonb, 'updatedAt', 0),
        0
    )
    on conflict (group_id, document_key) do nothing;

    select * into v_current
      from public.shared_documents
     where group_id = p_group_id and document_key = 'delivery_board'
     for update;

    -- An administrator's clear operation is a durable reset marker. A phone that
    -- has not received the empty revision yet may still try to upload its cached
    -- pre-reset list. Reject that stale payload and return the authoritative empty
    -- board so the client can replace its local cache instead of resurrecting data.
    if coalesce(v_current.payload->>'businessDay', '') = v_day::text
       and coalesce(v_current.payload->>'adminClearAt', '') ~ '^[0-9]+$' then
        v_admin_clear_at := (v_current.payload->>'adminClearAt')::bigint;
    end if;
    if coalesce(p_payload->>'adminClearAt', '') ~ '^[0-9]+$' then
        v_incoming_admin_clear_at := (p_payload->>'adminClearAt')::bigint;
    end if;
    if v_admin_clear_at > 0 and v_incoming_admin_clear_at < v_admin_clear_at then
        return jsonb_build_object(
            'ok', true,
            'conflict', true,
            'reset', true,
            'revision', v_current.revision,
            'payload', v_current.payload
        );
    end if;

    -- Never bring yesterday's board into the new 07:00 business day.
    if coalesce(v_current.payload->>'businessDay', '') = v_day::text then
        v_old_people := coalesce(v_current.payload->'people', '[]'::jsonb);
        v_old_tombstones := coalesce(v_current.payload->'tombstones', '[]'::jsonb);
    end if;
    v_incoming_people := p_payload->'people';
    v_incoming_tombstones := coalesce(p_payload->'tombstones', '[]'::jsonb);

    -- Merge rows by stable person id. A later per-person syncUpdatedAt wins;
    -- on an exact timestamp tie, the incoming change wins deterministically.
    select coalesce(jsonb_agg(chosen.item order by
        case when coalesce(chosen.item->>'orderIndex', '') ~ '^-?[0-9]+$' then (chosen.item->>'orderIndex')::integer else 0 end, chosen.id), '[]'::jsonb)
      into v_people
      from (
        select distinct on (candidate.id) candidate.id, candidate.item, candidate.stamp
          from (
            select
                item->>'id' as id,
                item,
                case when coalesce(item->>'syncUpdatedAt', '') ~ '^[0-9]+$'
                     then (item->>'syncUpdatedAt')::bigint
                     else 0 end as stamp,
                0 as source_order
              from jsonb_array_elements(v_old_people) as old_rows(item)
            union all
            select
                item->>'id' as id,
                item,
                case when coalesce(item->>'syncUpdatedAt', '') ~ '^[0-9]+$'
                     then (item->>'syncUpdatedAt')::bigint
                     else case when coalesce(p_payload->>'updatedAt', '') ~ '^[0-9]+$'
                               then (p_payload->>'updatedAt')::bigint else 0 end end as stamp,
                1 as source_order
              from jsonb_array_elements(v_incoming_people) as new_rows(item)
          ) as candidate
         where candidate.id is not null and candidate.id <> ''
         order by candidate.id, candidate.stamp desc, candidate.source_order desc
      ) as chosen
     where not exists (
        select 1
          from (
            select tombstone->>'id' as id,
                   case when coalesce(tombstone->>'deletedAt', '') ~ '^[0-9]+$'
                        then (tombstone->>'deletedAt')::bigint else 0 end as deleted_at
              from jsonb_array_elements(v_old_tombstones || v_incoming_tombstones) as tombstones(tombstone)
          ) as deleted
         where deleted.id = chosen.id and deleted.deleted_at >= chosen.stamp
     );

    -- Keep tombstones so a deleted person cannot reappear when an older phone reconnects.
    select coalesce(jsonb_agg(jsonb_build_object('id', merged.id, 'deletedAt', merged.deleted_at) order by merged.id), '[]'::jsonb)
      into v_tombstones
      from (
        select combined.id, max(combined.deleted_at) as deleted_at
          from (
            select tombstone->>'id' as id,
                   case when coalesce(tombstone->>'deletedAt', '') ~ '^[0-9]+$'
                        then (tombstone->>'deletedAt')::bigint else 0 end as deleted_at
              from jsonb_array_elements(v_old_tombstones || v_incoming_tombstones) as tombstones(tombstone)
          ) as combined
         where combined.id is not null and combined.id <> ''
         group by combined.id
      ) as merged;

    v_updated_at := greatest(
        case when coalesce(v_current.payload->>'updatedAt', '') ~ '^[0-9]+$'
             and coalesce(v_current.payload->>'businessDay', '') = v_day::text
             then (v_current.payload->>'updatedAt')::bigint else 0 end,
        case when coalesce(p_payload->>'updatedAt', '') ~ '^[0-9]+$'
             then (p_payload->>'updatedAt')::bigint else 0 end,
        (extract(epoch from now()) * 1000)::bigint
    );

    v_slot_mode_updated_at := greatest(
        case when coalesce(v_current.payload->>'businessDay', '') = v_day::text
                   and coalesce(v_current.payload->>'slotModeUpdatedAt', '') ~ '^[0-9]+$'
             then (v_current.payload->>'slotModeUpdatedAt')::bigint else 0 end,
        case when coalesce(p_payload->>'slotModeUpdatedAt', '') ~ '^[0-9]+$'
             then (p_payload->>'slotModeUpdatedAt')::bigint else 0 end
    );

    if (case when coalesce(p_payload->>'slotModeUpdatedAt', '') ~ '^[0-9]+$'
             then (p_payload->>'slotModeUpdatedAt')::bigint
             else 0 end)
       >= (case when coalesce(v_current.payload->>'businessDay', '') = v_day::text
                     and coalesce(v_current.payload->>'slotModeUpdatedAt', '') ~ '^[0-9]+$'
                then (v_current.payload->>'slotModeUpdatedAt')::bigint
                else 0 end) then
        v_slot_mode := coalesce(p_payload->>'slotMode', 'AUTO');
    else
        v_slot_mode := coalesce(v_current.payload->>'slotMode', 'AUTO');
    end if;

    v_current_source_revision := case
        when coalesce(v_current.payload->>'businessDay', '') = v_day::text
         and coalesce(v_current.payload->>'sourceRevision', '') ~ '^[0-9]+$'
        then (v_current.payload->>'sourceRevision')::bigint else 0 end;
    v_incoming_source_revision := case
        when coalesce(p_payload->>'sourceRevision', '') ~ '^[0-9]+$'
        then (p_payload->>'sourceRevision')::bigint else 0 end;
    v_source_revision := greatest(v_current_source_revision, v_incoming_source_revision);
    if v_incoming_source_revision >= v_current_source_revision
       and coalesce(p_payload->>'sourceText', '') <> '' then
        v_source_text := p_payload->>'sourceText';
    else
        v_source_text := coalesce(v_current.payload->>'sourceText', p_payload->>'sourceText', '');
    end if;

    v_next := jsonb_build_object(
        'active', true,
        'businessDay', v_day::text,
        'people', v_people,
        'tombstones', v_tombstones,
        'sourceText', v_source_text,
        'sourceRevision', v_source_revision,
        'slotMode', v_slot_mode,
        'slotModeUpdatedAt', v_slot_mode_updated_at,
        'updatedAt', v_updated_at,
        'adminClearAt', v_admin_clear_at
    );

    v_revision := v_current.revision + 1;
    update public.shared_documents
       set payload = v_next,
           revision = v_revision,
           updated_at = now(),
           updated_by = 'developer:invisible'
     where group_id = p_group_id and document_key = 'delivery_board';

    return jsonb_build_object('ok', true, 'conflict', false, 'revision', v_revision, 'payload', v_next);
end;
$$;
revoke all on function public.sync_merge_delivery_board(uuid, jsonb, text, text) from public, anon, authenticated;
grant execute on function public.sync_merge_delivery_board(uuid, jsonb, text, text) to service_role;
revoke all on function public.developer_merge_delivery_board(uuid, jsonb) from public, anon, authenticated;
grant execute on function public.developer_merge_delivery_board(uuid, jsonb) to service_role;

create or replace function public.replace_delivery_list(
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
    if coalesce(p_payload->>'businessDay', '') <> v_day::text
       or coalesce(p_board_payload->>'businessDay', '') <> v_day::text then
        raise exception 'Нельзя исправлять список другого рабочего дня';
    end if;
    if coalesce(jsonb_typeof(p_board_payload->'people'), '') <> 'array' then
        raise exception 'Поле people должно быть массивом';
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

revoke all on function public.replace_delivery_list(uuid, text, text, smallint, jsonb, text, jsonb) from public, anon, authenticated;
grant execute on function public.replace_delivery_list(uuid, text, text, smallint, jsonb, text, jsonb) to service_role;

-- Older builds uploaded the full per-device stats history into the shared document.
-- Keep only records explicitly marked as accepted shared-board snapshots; untagged
-- records cannot be reliably distinguished from personal/offline lists.
update public.shared_documents as d
   set payload = coalesce((
           select jsonb_agg(item order by item->>'hash')
             from jsonb_array_elements(d.payload) as stats_rows(item)
            where item->>'sharedBoardRecord' = 'true'
       ), '[]'::jsonb),
       revision = d.revision + 1,
       updated_at = now(),
       updated_by = 'system:stats_source_filter'
 where d.document_key in ('stats', 'stats_shared_v2')
   and jsonb_typeof(d.payload) = 'array'
   and exists (
       select 1
         from jsonb_array_elements(d.payload) as stats_rows(item)
        where coalesce(item->>'sharedBoardRecord', 'false') <> 'true'
   );

notify pgrst, 'reload schema';
commit;
