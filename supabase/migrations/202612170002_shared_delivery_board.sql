-- Kveli Delivery: a single, collaborative delivery board shared by all three drivers.
-- Apply once in Supabase SQL Editor after the original 202612170001 migration.

begin;

alter table public.shared_documents
    drop constraint if exists shared_documents_document_key_check;

alter table public.shared_documents
    add constraint shared_documents_document_key_check
    check (document_key in ('employees', 'stats', 'trip:1', 'trip:2', 'trip:3', 'delivery_board'));

-- Read only the shared board. Legacy trip snapshots are returned only until the
-- delivery_board document is first created, so the 3-second poll does not repeatedly
-- transfer employees, statistics, or the legacy snapshots.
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

    v_next := jsonb_build_object(
        'active', true,
        'businessDay', v_day::text,
        'people', v_people,
        'tombstones', v_tombstones,
        'slotMode', v_slot_mode,
        'slotModeUpdatedAt', v_slot_mode_updated_at,
        'updatedAt', v_updated_at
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

revoke all on function public.sync_pull_delivery_board(uuid, text, text) from public, anon, authenticated;
grant execute on function public.sync_pull_delivery_board(uuid, text, text) to service_role;
revoke all on function public.sync_merge_delivery_board(uuid, jsonb, text, text) from public, anon, authenticated;
grant execute on function public.sync_merge_delivery_board(uuid, jsonb, text, text) to service_role;

notify pgrst, 'reload schema';
commit;
