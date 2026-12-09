-- « Every N days » Tasks, and Tasks whose next Occurrence counts from the day the last one was done rather than
-- from its due date. Existing Tasks keep a fixed rhythm (counts_from = 'due', no interval).
alter table public.tasks
    add column interval_days integer check (interval_days between 2 and 60),
    add column counts_from text not null default 'due' check (counts_from in ('due', 'done'));

alter table public.tasks drop constraint tasks_recurrence_check;
alter table public.tasks
    add constraint tasks_recurrence_check
        check (recurrence in ('once', 'daily', 'weekly', 'monthly', 'every_n_days')),
    add constraint tasks_interval_matches_recurrence
        check ((recurrence = 'every_n_days') = (interval_days is not null));

-- Same function as in 20261124100000_tasks.sql, with the two new Task columns. An upsert from an app that predates
-- them leaves them unchanged, so an older device editing a Task's title does not reset its rhythm.
create or replace function public.apply_sync_operation(
    p_operation_key text,
    p_entity_type text,
    p_entity_id uuid,
    p_kind text,
    p_client_updated_at_epoch_millis bigint,
    p_payload jsonb
)
returns void
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_account_id uuid := auth.uid();
    v_table text;
    v_inserted_receipt text;
    v_owned_by_other_account boolean;
    v_server_now bigint := (extract(epoch from clock_timestamp()) * 1000)::bigint;
begin
    if p_entity_type not in ('task', 'task_occurrence') then
        perform public.apply_sync_operation_without_tasks(
            p_operation_key, p_entity_type, p_entity_id, p_kind, p_client_updated_at_epoch_millis, p_payload
        );
        return;
    end if;

    if v_account_id is null then
        raise exception using errcode = '28000', message = 'authentication required';
    end if;
    if nullif(p_operation_key, '') is null then
        raise exception using errcode = '22023', message = 'operation key is required';
    end if;
    if p_client_updated_at_epoch_millis < 0 then
        raise exception using errcode = '22023', message = 'client update time is invalid';
    end if;
    if p_kind not in ('upsert', 'delete') then
        raise exception using errcode = '22023', message = 'unsupported sync operation kind';
    end if;
    v_table := case p_entity_type when 'task' then 'tasks' else 'task_occurrences' end;

    insert into public.sync_operation_receipts(account_id, operation_key)
    values (v_account_id, p_operation_key)
    on conflict do nothing
    returning operation_key into v_inserted_receipt;
    if v_inserted_receipt is null then
        return;
    end if;

    execute format(
        'select exists(select 1 from public.%I where id = $1 and account_id <> $2)',
        v_table
    ) into v_owned_by_other_account using p_entity_id, v_account_id;
    if v_owned_by_other_account then
        raise exception using errcode = '42501', message = 'entity UUID belongs to another account';
    end if;

    if p_kind = 'delete' then
        execute format(
            'update public.%I
             set deleted_at_epoch_millis = $1,
                 client_updated_at_epoch_millis = $2,
                 server_updated_at_epoch_millis = $1,
                 server_version = server_version + 1,
                 last_operation_key = $3
             where id = $4 and account_id = $5
               and (client_updated_at_epoch_millis, last_operation_key) < ($2, $3)',
            v_table
        ) using v_server_now, p_client_updated_at_epoch_millis, p_operation_key, p_entity_id, v_account_id;
        return;
    end if;

    if p_payload is null or jsonb_typeof(p_payload) <> 'object' then
        raise exception using errcode = '22023', message = 'upsert payload must be a JSON object';
    end if;
    if nullif(p_payload->>'id', '')::uuid is distinct from p_entity_id then
        raise exception using errcode = '22023', message = 'payload id must match entity id';
    end if;

    if p_entity_type = 'task' then
        insert into public.tasks as stored (
            id, account_id, aquarium_id, title, recurrence, monthly_anchor_day, maintenance_action_type,
            interval_days, counts_from,
            server_version, client_updated_at_epoch_millis, server_updated_at_epoch_millis,
            deleted_at_epoch_millis, last_operation_key
        ) values (
            p_entity_id, v_account_id, (p_payload->>'aquarium_id')::uuid, p_payload->>'title',
            p_payload->>'recurrence', (p_payload->>'monthly_anchor_day')::integer,
            p_payload->>'maintenance_action_type',
            -- An app from before these fields does not send them: what it does not know stays as it was.
            case when p_payload ? 'interval_days' then (p_payload->>'interval_days')::integer
                else (select kept.interval_days from public.tasks kept
                      where kept.id = p_entity_id and kept.account_id = v_account_id) end,
            coalesce(
                p_payload->>'counts_from',
                (select kept.counts_from from public.tasks kept where kept.id = p_entity_id and kept.account_id = v_account_id),
                'due'
            ),
            1, p_client_updated_at_epoch_millis, v_server_now, null, p_operation_key
        ) on conflict (id) do update set
            aquarium_id = excluded.aquarium_id, title = excluded.title, recurrence = excluded.recurrence,
            monthly_anchor_day = excluded.monthly_anchor_day,
            maintenance_action_type = excluded.maintenance_action_type,
            interval_days = excluded.interval_days, counts_from = excluded.counts_from,
            server_version = stored.server_version + 1,
            client_updated_at_epoch_millis = excluded.client_updated_at_epoch_millis,
            server_updated_at_epoch_millis = excluded.server_updated_at_epoch_millis,
            deleted_at_epoch_millis = null, last_operation_key = excluded.last_operation_key
        where stored.account_id = v_account_id and
            (stored.client_updated_at_epoch_millis, stored.last_operation_key) <
            (excluded.client_updated_at_epoch_millis, excluded.last_operation_key);
    else
        insert into public.task_occurrences as stored (
            id, account_id, task_id, aquarium_id, title, due_year, due_month, due_day, minute_of_day,
            time_zone_id, resolution, resolved_at_epoch_millis, maintenance_action_type,
            server_version, client_updated_at_epoch_millis, server_updated_at_epoch_millis,
            deleted_at_epoch_millis, last_operation_key
        ) values (
            p_entity_id, v_account_id, (p_payload->>'task_id')::uuid, (p_payload->>'aquarium_id')::uuid,
            p_payload->>'title', (p_payload->>'due_year')::integer, (p_payload->>'due_month')::integer,
            (p_payload->>'due_day')::integer, (p_payload->>'minute_of_day')::integer,
            p_payload->>'time_zone_id', p_payload->>'resolution',
            (p_payload->>'resolved_at_epoch_millis')::bigint, p_payload->>'maintenance_action_type',
            1, p_client_updated_at_epoch_millis, v_server_now, null, p_operation_key
        ) on conflict (id) do update set
            task_id = excluded.task_id, aquarium_id = excluded.aquarium_id, title = excluded.title,
            due_year = excluded.due_year, due_month = excluded.due_month, due_day = excluded.due_day,
            minute_of_day = excluded.minute_of_day, time_zone_id = excluded.time_zone_id,
            resolution = excluded.resolution, resolved_at_epoch_millis = excluded.resolved_at_epoch_millis,
            maintenance_action_type = excluded.maintenance_action_type,
            server_version = stored.server_version + 1,
            client_updated_at_epoch_millis = excluded.client_updated_at_epoch_millis,
            server_updated_at_epoch_millis = excluded.server_updated_at_epoch_millis,
            deleted_at_epoch_millis = null, last_operation_key = excluded.last_operation_key
        where stored.account_id = v_account_id and
            (stored.client_updated_at_epoch_millis, stored.last_operation_key) <
            (excluded.client_updated_at_epoch_millis, excluded.last_operation_key);
    end if;
end;
$$;

revoke all on function public.apply_sync_operation(text, text, uuid, text, bigint, jsonb)
from public, anon, authenticated;
