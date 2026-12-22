-- Aquagenda V1 baseline: the whole server schema at the Google Play production launch.
-- It replaces the 27 migrations of the closed test (2026-10-06 to 2026-12-18), squashed when the database
-- was emptied for production. It was produced by replaying them and dumping the schema, minus the
-- Aquarium photos the app no longer has. Later changes go in new migrations after this one.




SET statement_timeout = 0;
SET lock_timeout = 0;
SET idle_in_transaction_session_timeout = 0;
SET client_encoding = 'UTF8';
SET standard_conforming_strings = on;
SELECT pg_catalog.set_config('search_path', '', false);
SET check_function_bodies = false;
SET xmloption = content;
SET client_min_messages = warning;
SET row_security = off;


CREATE EXTENSION IF NOT EXISTS "pg_net" WITH SCHEMA "extensions";






COMMENT ON SCHEMA "public" IS 'standard public schema';



CREATE EXTENSION IF NOT EXISTS "pg_stat_statements" WITH SCHEMA "extensions";






CREATE EXTENSION IF NOT EXISTS "pgcrypto" WITH SCHEMA "extensions";






CREATE EXTENSION IF NOT EXISTS "supabase_vault" WITH SCHEMA "vault";






CREATE EXTENSION IF NOT EXISTS "uuid-ossp" WITH SCHEMA "extensions";






CREATE OR REPLACE FUNCTION "public"."accept_aquarium_invitation"("p_token" "text") RETURNS "jsonb"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
declare
    v_caller uuid := auth.uid();
    v_state jsonb;
begin
    if v_caller is null then
        raise exception using errcode = '28000', message = 'authentication required';
    end if;
    -- Two invitations accepted at once by one account must not both see room under the Free limit.
    perform pg_catalog.pg_advisory_xact_lock(pg_catalog.hashtextextended(v_caller::text, 1401));
    perform 1 from public.aquariums
    where id = (
        select aquarium_id from public.aquarium_invitations
        where token_hash = pg_catalog.sha256(pg_catalog.convert_to(p_token, 'UTF8'))
    )
    for update;

    v_state := public.aquarium_invitation_state(p_token, v_caller);
    if v_state->>'status' <> 'ready' then
        return v_state;
    end if;
    if not exists (select 1 from public.profiles where account_id = v_caller) then
        return v_state || pg_catalog.jsonb_build_object('status', 'name_required');
    end if;
    insert into public.aquarium_members (aquarium_id, account_id, role)
    values ((v_state->>'aquarium_id')::uuid, v_caller, 'member');
    return v_state || pg_catalog.jsonb_build_object('status', 'joined');
end;
$$;


ALTER FUNCTION "public"."accept_aquarium_invitation"("p_token" "text") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."activate_claimed_pro_purchase"("p_account_id" "uuid", "p_product_id" "text", "p_purchase_token_hash" "text", "p_valid_until" timestamp with time zone, "p_latest_order_id" "text") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
begin
    if p_account_id is null
       or p_product_id not in ('aqualog_pro_annual', 'aqualog_pro_lifetime')
       or p_purchase_token_hash = ''
       or (p_product_id = 'aqualog_pro_lifetime' and p_valid_until is not null) then
        raise exception using errcode = '22023', message = 'invalid verified purchase activation';
    end if;
    if p_product_id = 'aqualog_pro_annual'
       and (p_valid_until is null or p_valid_until <= clock_timestamp()) then
        raise exception using errcode = '22023', message = 'active entitlement must expire in the future';
    end if;

    update public.play_purchase_verifications
    set purchase_status = 'active', valid_until = p_valid_until,
        latest_order_id = p_latest_order_id, verified_at = now()
    where purchase_token_hash = p_purchase_token_hash
      and account_id = p_account_id and product_id = p_product_id;
    if not found then
        raise exception using errcode = '42501', message = 'purchase claim belongs to another account';
    end if;

    insert into public.pro_entitlements as entitlement (
        account_id, product_id, status, valid_until, verified_at, updated_at
    ) values (p_account_id, p_product_id, 'active', p_valid_until, now(), now())
    on conflict (account_id) do update set
        product_id = excluded.product_id, status = excluded.status,
        valid_until = excluded.valid_until, verified_at = excluded.verified_at, updated_at = now();
end;
$$;


ALTER FUNCTION "public"."activate_claimed_pro_purchase"("p_account_id" "uuid", "p_product_id" "text", "p_purchase_token_hash" "text", "p_valid_until" timestamp with time zone, "p_latest_order_id" "text") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."add_aquarium_owner_membership"() RETURNS "trigger"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
begin
    insert into public.aquarium_members (aquarium_id, account_id, role)
    values (new.id, new.account_id, 'owner')
    on conflict do nothing;
    return new;
end;
$$;


ALTER FUNCTION "public"."add_aquarium_owner_membership"() OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."apply_sync_operation"("p_operation_key" "text", "p_entity_type" "text", "p_entity_id" "uuid", "p_kind" "text", "p_client_updated_at_epoch_millis" bigint, "p_payload" "jsonb") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $_$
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
$_$;


ALTER FUNCTION "public"."apply_sync_operation"("p_operation_key" "text", "p_entity_type" "text", "p_entity_id" "uuid", "p_kind" "text", "p_client_updated_at_epoch_millis" bigint, "p_payload" "jsonb") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."apply_sync_operation"("p_operation_key" "text", "p_entity_type" "text", "p_entity_id" "uuid", "p_kind" "text", "p_client_updated_at_epoch_millis" bigint, "p_base_server_version" bigint, "p_payload" "jsonb") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $_$
declare
    v_caller uuid := auth.uid();
    v_tenant uuid;
    v_table text;
    v_existing_account uuid;
    v_existing_aquarium uuid;
    v_target_aquarium uuid;
    v_previous_claim_sub text;
    v_kept_is_archived boolean;
    v_current_server_version bigint;
    v_assigned_server_version bigint;
    v_server_acceptance_order bigint;
begin
    if v_caller is null then
        raise exception using errcode = '28000', message = 'authentication required';
    end if;
    if p_base_server_version is null or p_base_server_version < 0 then
        raise exception using errcode = '22023', message = 'base server version is invalid';
    end if;

    v_table := case p_entity_type
        when 'aquarium' then 'aquariums'
        when 'parameter_definition' then 'parameter_definitions'
        when 'session' then 'sessions'
        when 'measurement' then 'measurements'
        when 'maintenance_action' then 'maintenance_actions'
        when 'event' then 'session_events'
        when 'inhabitant' then 'inhabitants'
        when 'task' then 'tasks'
        when 'task_occurrence' then 'task_occurrences'
        else null
    end;
    if v_table is null then
        raise exception using errcode = '22023', message = 'unsupported sync entity type';
    end if;

    -- The Aquarium the row is in now, and the one its payload puts it in.
    execute format('select account_id from public.%I where id = $1', v_table)
        into v_existing_account using p_entity_id;
    case
        when p_entity_type = 'aquarium' then
            v_existing_aquarium := case when v_existing_account is null then null else p_entity_id end;
            v_target_aquarium := p_entity_id;
        when p_entity_type in ('measurement', 'maintenance_action', 'event') then
            execute format(
                'select s.aquarium_id from public.%I c join public.sessions s on s.id = c.session_id where c.id = $1',
                v_table
            ) into v_existing_aquarium using p_entity_id;
            if p_kind = 'upsert' and p_payload ? 'session_id' then
                select aquarium_id into v_target_aquarium
                from public.sessions where id = (p_payload->>'session_id')::uuid;
            end if;
        else
            execute format('select aquarium_id from public.%I where id = $1', v_table)
                into v_existing_aquarium using p_entity_id;
            if p_kind = 'upsert' and p_payload ? 'aquarium_id' then
                v_target_aquarium := (p_payload->>'aquarium_id')::uuid;
            end if;
    end case;

    v_tenant := coalesce(
        v_existing_account,
        (select account_id from public.aquariums where id = v_target_aquarium),
        v_caller
    );

    if v_tenant <> v_caller then
        if (v_existing_aquarium is null and v_target_aquarium is null)
            or (v_existing_aquarium is not null
                and not public.is_aquarium_participant(v_existing_aquarium, v_caller))
            or (v_target_aquarium is not null
                and not public.is_aquarium_participant(v_target_aquarium, v_caller)) then
            raise exception using errcode = '42501', message = 'entity UUID belongs to another account';
        end if;
        if p_entity_type = 'aquarium' and p_kind = 'delete' then
            raise exception using errcode = '42501', message = 'only the owner can delete a shared Aquarium';
        end if;
    end if;

    -- One receipt can only ever be accepted once, even if an ambiguous response is replayed concurrently.
    perform pg_catalog.pg_advisory_xact_lock(
        pg_catalog.hashtextextended(v_tenant::text || ':' || p_operation_key, 1201)
    );
    if exists (
        select 1 from public.sync_operation_receipts
        where account_id = v_tenant and operation_key = p_operation_key
    ) then
        return;
    end if;

    -- Serialize all accepted writes for one entity, including its first insert.
    perform pg_catalog.pg_advisory_xact_lock(
        pg_catalog.hashtextextended(v_tenant::text || ':' || p_entity_type || ':' || p_entity_id::text, 1202)
    );
    execute format(
        'select server_version from public.%I where id = $1 and account_id = $2',
        v_table
    ) into v_current_server_version using p_entity_id, v_tenant;
    v_current_server_version := coalesce(v_current_server_version, 0);

    -- Archiving stays the owner's: a Member's upsert of the Aquarium keeps it.
    if p_entity_type = 'aquarium' and v_tenant <> v_caller then
        select is_archived into v_kept_is_archived
        from public.aquariums where id = p_entity_id;
    end if;

    -- The old six-argument function owns validation and entity mapping. Its ordering input now comes
    -- exclusively from this server sequence; the client timestamp and operation key cannot win LWW.
    v_server_acceptance_order := nextval('public.sync_acceptance_order_seq');
    if v_tenant <> v_caller then
        v_previous_claim_sub := pg_catalog.current_setting('request.jwt.claim.sub', true);
        perform pg_catalog.set_config('request.jwt.claim.sub', v_tenant::text, true);
    end if;
    perform public.apply_sync_operation(
        p_operation_key,
        p_entity_type,
        p_entity_id,
        p_kind,
        v_server_acceptance_order,
        p_payload
    );
    if v_tenant <> v_caller then
        perform pg_catalog.set_config('request.jwt.claim.sub', coalesce(v_previous_claim_sub, ''), true);
        if p_entity_type = 'aquarium' then
            update public.aquariums
            set is_archived = v_kept_is_archived
            where id = p_entity_id;
        end if;
    end if;

    if v_current_server_version = 0 and p_kind = 'upsert' and v_table in (
        'sessions', 'measurements', 'maintenance_actions', 'session_events', 'tasks', 'task_occurrences'
    ) then
        execute format('update public.%I set created_by = $1 where id = $2 and account_id = $3', v_table)
            using v_caller, p_entity_id, v_tenant;
    end if;

    execute format(
        'select server_version from public.%I where id = $1 and account_id = $2',
        v_table
    ) into v_assigned_server_version using p_entity_id, v_tenant;
    v_assigned_server_version := coalesce(v_assigned_server_version, v_current_server_version);

    update public.sync_operation_receipts
    set entity_type = p_entity_type,
        entity_id = p_entity_id,
        base_server_version = p_base_server_version,
        assigned_server_version = v_assigned_server_version,
        conflicted = p_base_server_version <> v_current_server_version
    where account_id = v_tenant and operation_key = p_operation_key;
end;
$_$;


ALTER FUNCTION "public"."apply_sync_operation"("p_operation_key" "text", "p_entity_type" "text", "p_entity_id" "uuid", "p_kind" "text", "p_client_updated_at_epoch_millis" bigint, "p_base_server_version" bigint, "p_payload" "jsonb") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."apply_sync_operation_without_analysis_interval"("p_operation_key" "text", "p_entity_type" "text", "p_entity_id" "uuid", "p_kind" "text", "p_client_updated_at_epoch_millis" bigint, "p_payload" "jsonb") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
begin
    perform public.apply_sync_operation_without_aquarium_archive(
        p_operation_key,
        p_entity_type,
        p_entity_id,
        p_kind,
        p_client_updated_at_epoch_millis,
        p_payload
    );
    if p_entity_type = 'aquarium' and p_kind = 'upsert' then
        update public.aquariums
        set is_archived = coalesce((p_payload->>'is_archived')::boolean, false)
        where id = p_entity_id and account_id = auth.uid();
    end if;
end;
$$;


ALTER FUNCTION "public"."apply_sync_operation_without_analysis_interval"("p_operation_key" "text", "p_entity_type" "text", "p_entity_id" "uuid", "p_kind" "text", "p_client_updated_at_epoch_millis" bigint, "p_payload" "jsonb") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."apply_sync_operation_without_aquarium_archive"("p_operation_key" "text", "p_entity_type" "text", "p_entity_id" "uuid", "p_kind" "text", "p_client_updated_at_epoch_millis" bigint, "p_payload" "jsonb") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $_$
declare
    v_account_id uuid := auth.uid();
    v_table text;
    v_inserted_receipt text;
    v_owned_by_other_account boolean;
    v_server_now bigint := (extract(epoch from clock_timestamp()) * 1000)::bigint;
begin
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

    v_table := case p_entity_type
        when 'aquarium' then 'aquariums'
        when 'parameter_definition' then 'parameter_definitions'
        when 'session' then 'sessions'
        when 'measurement' then 'measurements'
        when 'maintenance_action' then 'maintenance_actions'
        when 'event' then 'session_events'
        when 'inhabitant' then 'inhabitants'
        else null
    end;
    if v_table is null then
        raise exception using errcode = '22023', message = 'unsupported sync entity type';
    end if;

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

    case p_entity_type
        when 'aquarium' then
            insert into public.aquariums as stored (
                id, account_id, name, volume, volume_unit, created_at_epoch_millis, profile,
                server_version, client_updated_at_epoch_millis, server_updated_at_epoch_millis,
                deleted_at_epoch_millis, last_operation_key
            ) values (
                p_entity_id, v_account_id, p_payload->>'name', (p_payload->>'volume')::double precision,
                p_payload->>'volume_unit', (p_payload->>'created_at_epoch_millis')::bigint,
                p_payload->>'profile', 1, p_client_updated_at_epoch_millis, v_server_now, null, p_operation_key
            ) on conflict (id) do update set
                name = excluded.name, volume = excluded.volume, volume_unit = excluded.volume_unit,
                created_at_epoch_millis = excluded.created_at_epoch_millis, profile = excluded.profile,
                server_version = stored.server_version + 1,
                client_updated_at_epoch_millis = excluded.client_updated_at_epoch_millis,
                server_updated_at_epoch_millis = excluded.server_updated_at_epoch_millis,
                deleted_at_epoch_millis = null, last_operation_key = excluded.last_operation_key
            where stored.account_id = v_account_id and
                (stored.client_updated_at_epoch_millis, stored.last_operation_key) <
                (excluded.client_updated_at_epoch_millis, excluded.last_operation_key);
        when 'parameter_definition' then
            insert into public.parameter_definitions as stored (
                id, account_id, aquarium_id, parameter, is_active, position, unit, precision,
                indicative_minimum, indicative_maximum, server_version, client_updated_at_epoch_millis,
                server_updated_at_epoch_millis, deleted_at_epoch_millis, last_operation_key
            ) values (
                p_entity_id, v_account_id, (p_payload->>'aquarium_id')::uuid, p_payload->>'parameter',
                (p_payload->>'is_active')::boolean, (p_payload->>'position')::integer, p_payload->>'unit',
                (p_payload->>'precision')::integer, (p_payload->>'indicative_minimum')::double precision,
                (p_payload->>'indicative_maximum')::double precision, 1, p_client_updated_at_epoch_millis,
                v_server_now, null, p_operation_key
            ) on conflict (id) do update set
                aquarium_id = excluded.aquarium_id, parameter = excluded.parameter,
                is_active = excluded.is_active, position = excluded.position, unit = excluded.unit,
                precision = excluded.precision, indicative_minimum = excluded.indicative_minimum,
                indicative_maximum = excluded.indicative_maximum, server_version = stored.server_version + 1,
                client_updated_at_epoch_millis = excluded.client_updated_at_epoch_millis,
                server_updated_at_epoch_millis = excluded.server_updated_at_epoch_millis,
                deleted_at_epoch_millis = null, last_operation_key = excluded.last_operation_key
            where stored.account_id = v_account_id and
                (stored.client_updated_at_epoch_millis, stored.last_operation_key) <
                (excluded.client_updated_at_epoch_millis, excluded.last_operation_key);
        when 'session' then
            insert into public.sessions as stored (
                id, account_id, aquarium_id, occurred_at_epoch_millis, created_at_epoch_millis,
                server_version, client_updated_at_epoch_millis, server_updated_at_epoch_millis,
                deleted_at_epoch_millis, last_operation_key
            ) values (
                p_entity_id, v_account_id, (p_payload->>'aquarium_id')::uuid,
                (p_payload->>'occurred_at_epoch_millis')::bigint,
                (p_payload->>'created_at_epoch_millis')::bigint, 1,
                p_client_updated_at_epoch_millis, v_server_now, null, p_operation_key
            ) on conflict (id) do update set
                aquarium_id = excluded.aquarium_id, occurred_at_epoch_millis = excluded.occurred_at_epoch_millis,
                created_at_epoch_millis = excluded.created_at_epoch_millis,
                server_version = stored.server_version + 1,
                client_updated_at_epoch_millis = excluded.client_updated_at_epoch_millis,
                server_updated_at_epoch_millis = excluded.server_updated_at_epoch_millis,
                deleted_at_epoch_millis = null, last_operation_key = excluded.last_operation_key
            where stored.account_id = v_account_id and
                (stored.client_updated_at_epoch_millis, stored.last_operation_key) <
                (excluded.client_updated_at_epoch_millis, excluded.last_operation_key);
        when 'measurement' then
            insert into public.measurements as stored (
                id, account_id, session_id, parameter_definition_id, value, server_version,
                client_updated_at_epoch_millis, server_updated_at_epoch_millis,
                deleted_at_epoch_millis, last_operation_key
            ) values (
                p_entity_id, v_account_id, (p_payload->>'session_id')::uuid,
                (p_payload->>'parameter_definition_id')::uuid, (p_payload->>'value')::double precision,
                1, p_client_updated_at_epoch_millis, v_server_now, null, p_operation_key
            ) on conflict (id) do update set
                session_id = excluded.session_id, parameter_definition_id = excluded.parameter_definition_id,
                value = excluded.value, server_version = stored.server_version + 1,
                client_updated_at_epoch_millis = excluded.client_updated_at_epoch_millis,
                server_updated_at_epoch_millis = excluded.server_updated_at_epoch_millis,
                deleted_at_epoch_millis = null, last_operation_key = excluded.last_operation_key
            where stored.account_id = v_account_id and
                (stored.client_updated_at_epoch_millis, stored.last_operation_key) <
                (excluded.client_updated_at_epoch_millis, excluded.last_operation_key);
        when 'maintenance_action' then
            insert into public.maintenance_actions as stored (
                id, account_id, session_id, type, quantity, unit, product, server_version,
                client_updated_at_epoch_millis, server_updated_at_epoch_millis,
                deleted_at_epoch_millis, last_operation_key
            ) values (
                p_entity_id, v_account_id, (p_payload->>'session_id')::uuid, p_payload->>'type',
                (p_payload->>'quantity')::double precision, p_payload->>'unit', p_payload->>'product',
                1, p_client_updated_at_epoch_millis, v_server_now, null, p_operation_key
            ) on conflict (id) do update set
                session_id = excluded.session_id, type = excluded.type, quantity = excluded.quantity,
                unit = excluded.unit, product = excluded.product, server_version = stored.server_version + 1,
                client_updated_at_epoch_millis = excluded.client_updated_at_epoch_millis,
                server_updated_at_epoch_millis = excluded.server_updated_at_epoch_millis,
                deleted_at_epoch_millis = null, last_operation_key = excluded.last_operation_key
            where stored.account_id = v_account_id and
                (stored.client_updated_at_epoch_millis, stored.last_operation_key) <
                (excluded.client_updated_at_epoch_millis, excluded.last_operation_key);
        when 'event' then
            insert into public.session_events as stored (
                id, account_id, session_id, type, note, server_version,
                client_updated_at_epoch_millis, server_updated_at_epoch_millis,
                deleted_at_epoch_millis, last_operation_key
            ) values (
                p_entity_id, v_account_id, (p_payload->>'session_id')::uuid, p_payload->>'type',
                p_payload->>'note', 1, p_client_updated_at_epoch_millis, v_server_now, null, p_operation_key
            ) on conflict (id) do update set
                session_id = excluded.session_id, type = excluded.type, note = excluded.note,
                server_version = stored.server_version + 1,
                client_updated_at_epoch_millis = excluded.client_updated_at_epoch_millis,
                server_updated_at_epoch_millis = excluded.server_updated_at_epoch_millis,
                deleted_at_epoch_millis = null, last_operation_key = excluded.last_operation_key
            where stored.account_id = v_account_id and
                (stored.client_updated_at_epoch_millis, stored.last_operation_key) <
                (excluded.client_updated_at_epoch_millis, excluded.last_operation_key);
        when 'inhabitant' then
            insert into public.inhabitants as stored (
                id, account_id, aquarium_id, species_id, custom_name, family, count,
                added_at_epoch_millis, removed_at_epoch_millis, server_version,
                client_updated_at_epoch_millis, server_updated_at_epoch_millis,
                deleted_at_epoch_millis, last_operation_key
            ) values (
                p_entity_id, v_account_id, (p_payload->>'aquarium_id')::uuid, p_payload->>'species_id',
                p_payload->>'custom_name', p_payload->>'family', (p_payload->>'count')::integer,
                (p_payload->>'added_at_epoch_millis')::bigint, (p_payload->>'removed_at_epoch_millis')::bigint,
                1, p_client_updated_at_epoch_millis, v_server_now, null, p_operation_key
            ) on conflict (id) do update set
                aquarium_id = excluded.aquarium_id, species_id = excluded.species_id,
                custom_name = excluded.custom_name, family = excluded.family, count = excluded.count,
                added_at_epoch_millis = excluded.added_at_epoch_millis,
                removed_at_epoch_millis = excluded.removed_at_epoch_millis,
                server_version = stored.server_version + 1,
                client_updated_at_epoch_millis = excluded.client_updated_at_epoch_millis,
                server_updated_at_epoch_millis = excluded.server_updated_at_epoch_millis,
                deleted_at_epoch_millis = null, last_operation_key = excluded.last_operation_key
            where stored.account_id = v_account_id and
                (stored.client_updated_at_epoch_millis, stored.last_operation_key) <
                (excluded.client_updated_at_epoch_millis, excluded.last_operation_key);
    end case;
end;
$_$;


ALTER FUNCTION "public"."apply_sync_operation_without_aquarium_archive"("p_operation_key" "text", "p_entity_type" "text", "p_entity_id" "uuid", "p_kind" "text", "p_client_updated_at_epoch_millis" bigint, "p_payload" "jsonb") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."apply_sync_operation_without_tasks"("p_operation_key" "text", "p_entity_type" "text", "p_entity_id" "uuid", "p_kind" "text", "p_client_updated_at_epoch_millis" bigint, "p_payload" "jsonb") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
begin
    perform public.apply_sync_operation_without_analysis_interval(
        p_operation_key,
        p_entity_type,
        p_entity_id,
        p_kind,
        p_client_updated_at_epoch_millis,
        p_payload
    );
    if p_entity_type = 'parameter_definition' and p_kind = 'upsert' then
        update public.parameter_definitions
        set analysis_interval_days = case
            when p_payload ? 'analysis_interval_days' then (p_payload->>'analysis_interval_days')::integer
            else analysis_interval_days
        end
        where id = p_entity_id and account_id = auth.uid();
    end if;
end;
$$;


ALTER FUNCTION "public"."apply_sync_operation_without_tasks"("p_operation_key" "text", "p_entity_type" "text", "p_entity_id" "uuid", "p_kind" "text", "p_client_updated_at_epoch_millis" bigint, "p_payload" "jsonb") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."aquarium_invitation_state"("p_token" "text", "p_account_id" "uuid") RETURNS "jsonb"
    LANGUAGE "plpgsql" STABLE SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
declare
    v_aquarium_id uuid;
    v_aquarium_name text;
    v_owner_id uuid;
    v_expires_at timestamptz;
    v_status text;
begin
    select a.id, a.name, a.account_id, i.expires_at
        into v_aquarium_id, v_aquarium_name, v_owner_id, v_expires_at
    from public.aquarium_invitations i
    join public.aquariums a on a.id = i.aquarium_id
    where i.token_hash = pg_catalog.sha256(pg_catalog.convert_to(p_token, 'UTF8'))
      and not a.is_archived;

    if v_aquarium_id is null then
        return pg_catalog.jsonb_build_object('status', 'invalid');
    end if;
    if v_expires_at <= pg_catalog.clock_timestamp() then
        return pg_catalog.jsonb_build_object('status', 'expired');
    end if;

    v_status := case
        when v_owner_id = p_account_id then 'owner'
        when public.is_aquarium_participant(v_aquarium_id, p_account_id) then 'already_member'
        when (select count(*) from public.aquarium_members where aquarium_id = v_aquarium_id) >= 6 then 'full'
        when not exists (
            select 1 from public.pro_entitlements e
            where e.account_id = p_account_id
              and e.status = 'active'
              and (
                  e.product_id = 'aqualog_pro_lifetime'
                  or e.valid_until is null
                  or e.valid_until > pg_catalog.clock_timestamp()
              )
        ) and (
            select count(*)
            from public.aquarium_members m
            join public.aquariums a on a.id = m.aquarium_id
            where m.account_id = p_account_id and not a.is_archived
        ) >= 2 then 'aquarium_limit'
        else 'ready'
    end;

    return pg_catalog.jsonb_build_object(
        'status', v_status,
        'aquarium_id', v_aquarium_id,
        'aquarium_name', v_aquarium_name,
        'owner_name', (select display_name from public.profiles where account_id = v_owner_id),
        'expires_at', v_expires_at
    );
end;
$$;


ALTER FUNCTION "public"."aquarium_invitation_state"("p_token" "text", "p_account_id" "uuid") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."can_read_aquarium"("p_aquarium_id" "uuid") RETURNS boolean
    LANGUAGE "sql" STABLE SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
    select public.is_aquarium_participant(p_aquarium_id, (select auth.uid()));
$$;


ALTER FUNCTION "public"."can_read_aquarium"("p_aquarium_id" "uuid") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."can_read_session"("p_session_id" "uuid") RETURNS boolean
    LANGUAGE "sql" STABLE SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
    select exists (
        select 1 from public.sessions s
        join public.aquarium_members m on m.aquarium_id = s.aquarium_id
        where s.id = p_session_id and m.account_id = (select auth.uid())
    );
$$;


ALTER FUNCTION "public"."can_read_session"("p_session_id" "uuid") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."claim_activity_notifications"("p_limit" integer DEFAULT 500) RETURNS TABLE("token" "text", "kind" "text", "aquarium_id" "uuid", "aquarium_name" "text", "actor_name" "text", "activities" integer, "task_title" "text", "species_id" "text", "custom_name" "text", "animals" integer)
    LANGUAGE "sql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
    with claimed as (
        delete from public.activity_events
        where id in (
            select id from public.activity_events order by id limit p_limit for update skip locked
        )
        returning *
    ),
    deliveries as (
        select t.token, e.*
        from claimed e
        join public.aquarium_members m on m.aquarium_id = e.aquarium_id
        join public.device_push_tokens t on t.account_id = m.account_id
        left join public.activity_notification_settings s
            on s.aquarium_id = e.aquarium_id and s.account_id = m.account_id
        where e.created_at > pg_catalog.clock_timestamp() - interval '1 hour'
          and m.account_id is distinct from e.actor_id
          and (
              e.kind = 'recovery'
              or s.account_id is null
              or case e.kind
                  when 'session' then s.sessions
                  when 'task' then s.tasks and not (e.task_id = any (s.muted_task_ids))
                  else s.inhabitants
              end
          )
    )
    select
        d.token,
        d.kind,
        d.aquarium_id,
        a.name,
        p.display_name,
        count(*)::integer,
        case when count(*) = 1 then min(d.title) end,
        case when count(*) = 1 then min(d.species_id) end,
        case when count(*) = 1 then min(d.custom_name) end,
        case when count(*) = 1 then min(d.animals) end
    from deliveries d
    join public.aquariums a on a.id = d.aquarium_id
    left join public.profiles p on p.account_id = d.actor_id
    group by d.token, d.kind, d.aquarium_id, d.actor_id, a.name, p.display_name;
$$;


ALTER FUNCTION "public"."claim_activity_notifications"("p_limit" integer) OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."claim_logsnag_delivery"("p_event_hash" "text") RETURNS "text"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
declare item public.logsnag_deliveries;
begin
    insert into public.logsnag_deliveries(event_hash) values(p_event_hash) on conflict do nothing;
    select * into item from public.logsnag_deliveries where event_hash=p_event_hash for update;
    if item.status='sent' then return 'sent'; end if;
    if item.lease_until > clock_timestamp() then return 'busy'; end if;
    update public.logsnag_deliveries set lease_until=clock_timestamp()+interval '90 seconds' where event_hash=p_event_hash;
    return 'claimed';
end;
$$;


ALTER FUNCTION "public"."claim_logsnag_delivery"("p_event_hash" "text") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."claim_verified_pro_purchase"("p_account_id" "uuid", "p_product_id" "text", "p_purchase_token_hash" "text", "p_purchase_token_ciphertext" "text", "p_valid_until" timestamp with time zone, "p_latest_order_id" "text") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
begin
    if p_account_id is null
       or p_product_id not in ('aqualog_pro_annual', 'aqualog_pro_lifetime')
       or p_purchase_token_hash = ''
       or p_purchase_token_ciphertext = ''
       or (p_product_id = 'aqualog_pro_annual' and p_valid_until is null)
       or (p_product_id = 'aqualog_pro_lifetime' and p_valid_until is not null) then
        raise exception using errcode = '22023', message = 'invalid verified purchase claim';
    end if;

    insert into public.play_purchase_verifications as stored (
        purchase_token_hash, purchase_token_ciphertext, account_id, product_id,
        purchase_status, valid_until, latest_order_id, verified_at
    ) values (
        p_purchase_token_hash, p_purchase_token_ciphertext, p_account_id, p_product_id,
        'inactive', p_valid_until, p_latest_order_id, now()
    )
    on conflict (purchase_token_hash) do update set
        purchase_token_ciphertext = excluded.purchase_token_ciphertext,
        valid_until = excluded.valid_until,
        latest_order_id = excluded.latest_order_id,
        verified_at = now()
    where stored.account_id = p_account_id and stored.product_id = p_product_id;

    if not found then
        raise exception using errcode = '42501', message = 'purchase token belongs to another account';
    end if;
end;
$$;


ALTER FUNCTION "public"."claim_verified_pro_purchase"("p_account_id" "uuid", "p_product_id" "text", "p_purchase_token_hash" "text", "p_purchase_token_ciphertext" "text", "p_valid_until" timestamp with time zone, "p_latest_order_id" "text") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."complete_logsnag_delivery"("p_event_hash" "text", "p_delivered" boolean) RETURNS "void"
    LANGUAGE "sql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
    update public.logsnag_deliveries set status=case when p_delivered then 'sent' else 'pending' end, lease_until=null
    where event_hash=p_event_hash and status <> 'sent';
$$;


ALTER FUNCTION "public"."complete_logsnag_delivery"("p_event_hash" "text", "p_delivered" boolean) OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."create_aquarium_invitation"("p_aquarium_id" "uuid") RETURNS "jsonb"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
declare
    v_caller uuid := auth.uid();
    v_token text;
    v_expires_at timestamptz := pg_catalog.clock_timestamp() + interval '7 days';
begin
    if v_caller is null then
        raise exception using errcode = '28000', message = 'authentication required';
    end if;
    -- Creating, revoking, accepting and removing all lock the Aquarium first, so a link replaced or revoked
    -- while someone accepts it either lets them in before or refuses them after, never both.
    perform 1 from public.aquariums
    where id = p_aquarium_id and account_id = v_caller and not is_archived
    for update;
    if not found then
        return pg_catalog.jsonb_build_object('status', 'unavailable');
    end if;
    if not exists (select 1 from public.profiles where account_id = v_caller) then
        return pg_catalog.jsonb_build_object('status', 'name_required');
    end if;
    if (select count(*) from public.aquarium_members where aquarium_id = p_aquarium_id) >= 6 then
        return pg_catalog.jsonb_build_object('status', 'full');
    end if;

    -- 24 random bytes: 32 characters of URL-safe base64, without padding.
    v_token := pg_catalog.translate(pg_catalog.encode(extensions.gen_random_bytes(24), 'base64'), '+/', '-_');
    insert into public.aquarium_invitations (aquarium_id, token_hash, expires_at)
    values (p_aquarium_id, pg_catalog.sha256(pg_catalog.convert_to(v_token, 'UTF8')), v_expires_at)
    on conflict (aquarium_id) do update
    set token_hash = excluded.token_hash, created_at = pg_catalog.clock_timestamp(), expires_at = excluded.expires_at;

    return pg_catalog.jsonb_build_object('status', 'created', 'token', v_token, 'expires_at', v_expires_at);
end;
$$;


ALTER FUNCTION "public"."create_aquarium_invitation"("p_aquarium_id" "uuid") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."default_created_by"() RETURNS "trigger"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
begin
    new.created_by := coalesce(new.created_by, (select u.id from auth.users u where u.id = auth.uid()));
    return new;
end;
$$;


ALTER FUNCTION "public"."default_created_by"() OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."delete_abandoned_aquarium"() RETURNS "trigger"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
declare
    v_tenant uuid;
begin
    select account_id into v_tenant from public.aquariums
    where id = old.aquarium_id and awaiting_recovery_since is not null
    for update;
    if found and not exists (select 1 from public.aquarium_members where aquarium_id = old.aquarium_id) then
        delete from public.aquariums where id = old.aquarium_id;
        delete from public.sync_operation_receipts where account_id = v_tenant;
    end if;
    return null;
end;
$$;


ALTER FUNCTION "public"."delete_abandoned_aquarium"() OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."delete_account_data"("p_operation_key" "text") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
declare
    v_account_id uuid := auth.uid();
begin
    if v_account_id is null then
        raise exception using errcode = '28000', message = 'authentication required';
    end if;
    if nullif(trim(p_operation_key), '') is null or length(p_operation_key) > 200 then
        raise exception using errcode = '22023', message = 'deletion operation key is invalid';
    end if;

    perform pg_catalog.pg_advisory_xact_lock(
        pg_catalog.hashtextextended(v_account_id::text || ':' || p_operation_key, 1301)
    );
    if exists (
        select 1 from public.account_deletion_receipts
        where account_id = v_account_id and operation_key = p_operation_key
    ) then
        return;
    end if;

    perform public.delete_owned_account_rows(v_account_id);

    insert into public.account_deletion_receipts(account_id, operation_key)
    values (v_account_id, p_operation_key);
end;
$$;


ALTER FUNCTION "public"."delete_account_data"("p_operation_key" "text") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."delete_owned_account_rows"("p_account_id" "uuid") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
declare
    v_aquarium_id uuid;
begin
    for v_aquarium_id in
        select a.id from public.aquariums a
        where a.account_id = p_account_id
          and exists (
              select 1 from public.aquarium_members m
              where m.aquarium_id = a.id and m.account_id <> p_account_id
          )
        order by a.id
        for update of a
    loop
        perform public.move_aquarium_tenant(v_aquarium_id, p_account_id, pg_catalog.gen_random_uuid());
        update public.aquariums set awaiting_recovery_since = pg_catalog.clock_timestamp() where id = v_aquarium_id;
        delete from public.aquarium_invitations where aquarium_id = v_aquarium_id;
        delete from public.aquarium_members where aquarium_id = v_aquarium_id and account_id = p_account_id;
    end loop;

    -- Children are explicit so this stays correct if a relationship stops cascading.
    delete from public.measurements where account_id = p_account_id;
    delete from public.maintenance_actions where account_id = p_account_id;
    delete from public.session_events where account_id = p_account_id;
    delete from public.sessions where account_id = p_account_id;
    delete from public.parameter_definitions where account_id = p_account_id;
    delete from public.task_occurrences where account_id = p_account_id;
    delete from public.tasks where account_id = p_account_id;
    delete from public.inhabitants where account_id = p_account_id;
    delete from public.aquariums where account_id = p_account_id;
    delete from public.sync_operation_receipts where account_id = p_account_id;
end;
$$;


ALTER FUNCTION "public"."delete_owned_account_rows"("p_account_id" "uuid") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."delete_rows_of_deleted_account"() RETURNS "trigger"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
begin
    perform public.delete_owned_account_rows(old.id);
    return old;
end;
$$;


ALTER FUNCTION "public"."delete_rows_of_deleted_account"() OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."enforce_aquarium_participant_limit"() RETURNS "trigger"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
begin
    perform 1 from public.aquariums where id = new.aquarium_id for update;
    if (select count(*) from public.aquarium_members where aquarium_id = new.aquarium_id) >= 6 then
        raise exception using errcode = '23514', message = 'an Aquarium has at most six participants';
    end if;
    return new;
end;
$$;


ALTER FUNCTION "public"."enforce_aquarium_participant_limit"() OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."forget_push_tokens"("p_tokens" "text"[]) RETURNS "void"
    LANGUAGE "sql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
    delete from public.device_push_tokens where token = any (p_tokens);
$$;


ALTER FUNCTION "public"."forget_push_tokens"("p_tokens" "text"[]) OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."inhabitant_activity"() RETURNS "trigger"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
begin
    if new.deleted_at_epoch_millis is not null then
        return null;
    end if;
    if tg_op = 'INSERT' and new.removed_at_epoch_millis is null and public.is_recent(new.added_at_epoch_millis) then
        perform public.record_activity(
            new.aquarium_id, public.requesting_account(), 'inhabitants_added',
            p_species_id => new.species_id, p_custom_name => new.custom_name, p_animals => new.count
        );
    elsif new.removed_at_epoch_millis is not null
        and (tg_op = 'INSERT' or old.removed_at_epoch_millis is null)
        and public.is_recent(new.removed_at_epoch_millis) then
        perform public.record_activity(
            new.aquarium_id, public.requesting_account(), 'inhabitants_removed',
            p_species_id => new.species_id, p_custom_name => new.custom_name, p_animals => new.count
        );
    end if;
    return null;
end;
$$;


ALTER FUNCTION "public"."inhabitant_activity"() OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."is_aquarium_participant"("p_aquarium_id" "uuid", "p_account_id" "uuid") RETURNS boolean
    LANGUAGE "sql" STABLE SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
    select exists (
        select 1 from public.aquarium_members
        where aquarium_id = p_aquarium_id and account_id = p_account_id
    );
$$;


ALTER FUNCTION "public"."is_aquarium_participant"("p_aquarium_id" "uuid", "p_account_id" "uuid") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."is_recent"("p_epoch_millis" bigint) RETURNS boolean
    LANGUAGE "sql" STABLE
    SET "search_path" TO ''
    AS $$
    select p_epoch_millis > (extract(epoch from pg_catalog.clock_timestamp()) * 1000)::bigint - 7 * 86400000;
$$;


ALTER FUNCTION "public"."is_recent"("p_epoch_millis" bigint) OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."leave_aquarium"("p_aquarium_id" "uuid") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
begin
    if auth.uid() is null then
        raise exception using errcode = '28000', message = 'authentication required';
    end if;
    if exists (select 1 from public.aquariums where id = p_aquarium_id and account_id = auth.uid()) then
        raise exception using errcode = '42501', message = 'the owner cannot leave their Aquarium';
    end if;
    delete from public.aquarium_members
    where aquarium_id = p_aquarium_id and account_id = auth.uid() and role = 'member';
end;
$$;


ALTER FUNCTION "public"."leave_aquarium"("p_aquarium_id" "uuid") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."migrate_initial_copy"("p_copy" "jsonb") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
declare
    v_account_id uuid := auth.uid();
begin
    if v_account_id is null then
        raise exception using errcode = '28000', message = 'authentication required';
    end if;
    if p_copy is null or jsonb_typeof(p_copy) <> 'object' then
        raise exception using errcode = '22023', message = 'initial copy must be a JSON object';
    end if;
    if nullif(p_copy->>'accountId', '')::uuid is distinct from v_account_id then
        raise exception using errcode = '42501', message = 'accountId must match the authenticated user';
    end if;

    if exists (
        select 1 from public.aquariums stored
        join jsonb_array_elements(coalesce(p_copy->'aquariums', '[]'::jsonb)) incoming
          on stored.id = (incoming->>'id')::uuid
        where stored.account_id <> v_account_id
    ) or exists (
        select 1 from public.parameter_definitions stored
        join jsonb_array_elements(coalesce(p_copy->'parameterDefinitions', '[]'::jsonb)) incoming
          on stored.id = (incoming->>'id')::uuid
        where stored.account_id <> v_account_id
    ) or exists (
        select 1 from public.sessions stored
        join jsonb_array_elements(coalesce(p_copy->'sessions', '[]'::jsonb)) incoming
          on stored.id = (incoming->>'id')::uuid
        where stored.account_id <> v_account_id
    ) or exists (
        select 1 from public.measurements stored
        join jsonb_array_elements(coalesce(p_copy->'measurements', '[]'::jsonb)) incoming
          on stored.id = (incoming->>'id')::uuid
        where stored.account_id <> v_account_id
    ) or exists (
        select 1 from public.maintenance_actions stored
        join jsonb_array_elements(coalesce(p_copy->'maintenanceActions', '[]'::jsonb)) incoming
          on stored.id = (incoming->>'id')::uuid
        where stored.account_id <> v_account_id
    ) or exists (
        select 1 from public.session_events stored
        join jsonb_array_elements(coalesce(p_copy->'events', '[]'::jsonb)) incoming
          on stored.id = (incoming->>'id')::uuid
        where stored.account_id <> v_account_id
    ) then
        raise exception using errcode = '42501', message = 'a local UUID already belongs to another account';
    end if;

    insert into public.aquariums as stored (
        id, account_id, name, volume, volume_unit, created_at_epoch_millis, profile
    )
    select id, v_account_id, name, volume, volume_unit, created_at_epoch_millis, profile
    from jsonb_to_recordset(coalesce(p_copy->'aquariums', '[]'::jsonb)) as incoming(
        id uuid,
        name text,
        volume double precision,
        "volumeUnit" text,
        "createdAtEpochMillis" bigint,
        profile text
    )
    cross join lateral (
        select incoming."volumeUnit" as volume_unit,
               incoming."createdAtEpochMillis" as created_at_epoch_millis
    ) mapped
    on conflict (id) do update set
        name = excluded.name,
        volume = excluded.volume,
        volume_unit = excluded.volume_unit,
        created_at_epoch_millis = excluded.created_at_epoch_millis,
        profile = excluded.profile
    where stored.account_id = v_account_id;

    insert into public.parameter_definitions as stored (
        id, account_id, aquarium_id, parameter, is_active, position, unit, precision,
        indicative_minimum, indicative_maximum
    )
    select id, v_account_id, aquarium_id, parameter, is_active, position, unit, precision,
           indicative_minimum, indicative_maximum
    from jsonb_to_recordset(coalesce(p_copy->'parameterDefinitions', '[]'::jsonb)) as incoming(
        id uuid,
        "aquariumId" uuid,
        parameter text,
        "isActive" boolean,
        position integer,
        unit text,
        precision integer,
        "indicativeMinimum" double precision,
        "indicativeMaximum" double precision
    )
    cross join lateral (
        select incoming."aquariumId" as aquarium_id,
               incoming."isActive" as is_active,
               incoming."indicativeMinimum" as indicative_minimum,
               incoming."indicativeMaximum" as indicative_maximum
    ) mapped
    on conflict (id) do update set
        aquarium_id = excluded.aquarium_id,
        parameter = excluded.parameter,
        is_active = excluded.is_active,
        position = excluded.position,
        unit = excluded.unit,
        precision = excluded.precision,
        indicative_minimum = excluded.indicative_minimum,
        indicative_maximum = excluded.indicative_maximum
    where stored.account_id = v_account_id;

    insert into public.sessions as stored (
        id, account_id, aquarium_id, occurred_at_epoch_millis, created_at_epoch_millis
    )
    select id, v_account_id, aquarium_id, occurred_at_epoch_millis, created_at_epoch_millis
    from jsonb_to_recordset(coalesce(p_copy->'sessions', '[]'::jsonb)) as incoming(
        id uuid,
        "aquariumId" uuid,
        "occurredAtEpochMillis" bigint,
        "createdAtEpochMillis" bigint
    )
    cross join lateral (
        select incoming."aquariumId" as aquarium_id,
               incoming."occurredAtEpochMillis" as occurred_at_epoch_millis,
               incoming."createdAtEpochMillis" as created_at_epoch_millis
    ) mapped
    on conflict (id) do update set
        aquarium_id = excluded.aquarium_id,
        occurred_at_epoch_millis = excluded.occurred_at_epoch_millis,
        created_at_epoch_millis = excluded.created_at_epoch_millis
    where stored.account_id = v_account_id;

    insert into public.measurements as stored (
        id, account_id, session_id, parameter_definition_id, value
    )
    select id, v_account_id, session_id, parameter_definition_id, value
    from jsonb_to_recordset(coalesce(p_copy->'measurements', '[]'::jsonb)) as incoming(
        id uuid,
        "sessionId" uuid,
        "parameterDefinitionId" uuid,
        value double precision
    )
    cross join lateral (
        select incoming."sessionId" as session_id,
               incoming."parameterDefinitionId" as parameter_definition_id
    ) mapped
    on conflict (id) do update set
        session_id = excluded.session_id,
        parameter_definition_id = excluded.parameter_definition_id,
        value = excluded.value
    where stored.account_id = v_account_id;

    insert into public.maintenance_actions as stored (
        id, account_id, session_id, type, quantity, unit, product
    )
    select id, v_account_id, session_id, type, quantity, unit, product
    from jsonb_to_recordset(coalesce(p_copy->'maintenanceActions', '[]'::jsonb)) as incoming(
        id uuid,
        "sessionId" uuid,
        type text,
        quantity double precision,
        unit text,
        product text
    )
    cross join lateral (select incoming."sessionId" as session_id) mapped
    on conflict (id) do update set
        session_id = excluded.session_id,
        type = excluded.type,
        quantity = excluded.quantity,
        unit = excluded.unit,
        product = excluded.product
    where stored.account_id = v_account_id;

    insert into public.session_events as stored (
        id, account_id, session_id, type, note
    )
    select id, v_account_id, session_id, type, note
    from jsonb_to_recordset(coalesce(p_copy->'events', '[]'::jsonb)) as incoming(
        id uuid,
        "sessionId" uuid,
        type text,
        note text
    )
    cross join lateral (select incoming."sessionId" as session_id) mapped
    on conflict (id) do update set
        session_id = excluded.session_id,
        type = excluded.type,
        note = excluded.note
    where stored.account_id = v_account_id;
end;
$$;


ALTER FUNCTION "public"."migrate_initial_copy"("p_copy" "jsonb") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."move_aquarium_tenant"("p_aquarium_id" "uuid", "p_from" "uuid", "p_to" "uuid") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
begin
    set constraints all deferred;
    update public.measurements c set account_id = p_to
    from public.sessions s
    where s.id = c.session_id and s.aquarium_id = p_aquarium_id and c.account_id = p_from;
    update public.maintenance_actions c set account_id = p_to
    from public.sessions s
    where s.id = c.session_id and s.aquarium_id = p_aquarium_id and c.account_id = p_from;
    update public.session_events c set account_id = p_to
    from public.sessions s
    where s.id = c.session_id and s.aquarium_id = p_aquarium_id and c.account_id = p_from;
    update public.task_occurrences set account_id = p_to where aquarium_id = p_aquarium_id and account_id = p_from;
    update public.tasks set account_id = p_to where aquarium_id = p_aquarium_id and account_id = p_from;
    update public.inhabitants set account_id = p_to where aquarium_id = p_aquarium_id and account_id = p_from;
    update public.sessions set account_id = p_to where aquarium_id = p_aquarium_id and account_id = p_from;
    update public.parameter_definitions set account_id = p_to
    where aquarium_id = p_aquarium_id and account_id = p_from;
    update public.aquariums set account_id = p_to where id = p_aquarium_id and account_id = p_from;
    set constraints all immediate;
end;
$$;


ALTER FUNCTION "public"."move_aquarium_tenant"("p_aquarium_id" "uuid", "p_from" "uuid", "p_to" "uuid") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."preview_aquarium_invitation"("p_token" "text") RETURNS "jsonb"
    LANGUAGE "plpgsql" STABLE SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
begin
    if auth.uid() is null then
        raise exception using errcode = '28000', message = 'authentication required';
    end if;
    return public.aquarium_invitation_state(p_token, auth.uid());
end;
$$;


ALTER FUNCTION "public"."preview_aquarium_invitation"("p_token" "text") OWNER TO "postgres";

SET default_tablespace = '';

SET default_table_access_method = "heap";


CREATE TABLE IF NOT EXISTS "public"."aquariums" (
    "id" "uuid" NOT NULL,
    "account_id" "uuid" NOT NULL,
    "name" "text" NOT NULL,
    "volume" double precision NOT NULL,
    "volume_unit" "text" NOT NULL,
    "created_at_epoch_millis" bigint NOT NULL,
    "profile" "text" NOT NULL,
    "server_version" bigint DEFAULT 1 NOT NULL,
    "client_updated_at_epoch_millis" bigint DEFAULT 0 NOT NULL,
    "server_updated_at_epoch_millis" bigint DEFAULT ((EXTRACT(epoch FROM "clock_timestamp"()) * (1000)::numeric))::bigint NOT NULL,
    "deleted_at_epoch_millis" bigint,
    "last_operation_key" "text" DEFAULT ''::"text" NOT NULL,
    "is_archived" boolean DEFAULT false NOT NULL,
    "awaiting_recovery_since" timestamp with time zone,
    CONSTRAINT "aquariums_volume_check" CHECK (("volume" > (0)::double precision))
);


ALTER TABLE "public"."aquariums" OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."pro_covered"("p_aquarium" "public"."aquariums") RETURNS boolean
    LANGUAGE "sql" STABLE SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
    select exists (
        select 1
        from public.aquariums a
        join public.pro_entitlements e on e.account_id = a.account_id
        where a.id = p_aquarium.id
          and public.can_read_aquarium(a.id)
          and e.status = 'active'
          and (
              e.product_id = 'aqualog_pro_lifetime'
              or e.valid_until is null
              or e.valid_until > clock_timestamp()
          )
    );
$$;


ALTER FUNCTION "public"."pro_covered"("p_aquarium" "public"."aquariums") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."record_activity"("p_aquarium_id" "uuid", "p_actor_id" "uuid", "p_kind" "text", "p_task_id" "uuid" DEFAULT NULL::"uuid", "p_title" "text" DEFAULT NULL::"text", "p_species_id" "text" DEFAULT NULL::"text", "p_custom_name" "text" DEFAULT NULL::"text", "p_animals" integer DEFAULT NULL::integer) RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
begin
    if p_actor_id is null
        or (select count(*) from public.aquarium_members where aquarium_id = p_aquarium_id) < 2 then
        return;
    end if;
    insert into public.activity_events (aquarium_id, actor_id, kind, task_id, title, species_id, custom_name, animals)
    values (p_aquarium_id, p_actor_id, p_kind, p_task_id, p_title, p_species_id, p_custom_name, p_animals);
end;
$$;


ALTER FUNCTION "public"."record_activity"("p_aquarium_id" "uuid", "p_actor_id" "uuid", "p_kind" "text", "p_task_id" "uuid", "p_title" "text", "p_species_id" "text", "p_custom_name" "text", "p_animals" integer) OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."recover_aquarium"("p_aquarium_id" "uuid") RETURNS "jsonb"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
declare
    v_caller uuid := auth.uid();
    v_tenant uuid;
    v_waiting_since timestamptz;
begin
    if v_caller is null then
        raise exception using errcode = '28000', message = 'authentication required';
    end if;
    select account_id, awaiting_recovery_since into v_tenant, v_waiting_since
    from public.aquariums where id = p_aquarium_id
    for update;
    if not found or not public.is_aquarium_participant(p_aquarium_id, v_caller) then
        return pg_catalog.jsonb_build_object('status', 'unavailable');
    end if;
    if v_waiting_since is null then
        return pg_catalog.jsonb_build_object('status', case when v_tenant = v_caller then 'recovered' else 'taken' end);
    end if;

    perform public.move_aquarium_tenant(p_aquarium_id, v_tenant, v_caller);
    update public.aquariums set awaiting_recovery_since = null where id = p_aquarium_id;
    update public.aquarium_members set role = 'owner' where aquarium_id = p_aquarium_id and account_id = v_caller;
    delete from public.sync_operation_receipts where account_id = v_tenant;
    return pg_catalog.jsonb_build_object('status', 'recovered');
end;
$$;


ALTER FUNCTION "public"."recover_aquarium"("p_aquarium_id" "uuid") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."recovery_activity"() RETURNS "trigger"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
begin
    if old.awaiting_recovery_since is null and new.awaiting_recovery_since is not null then
        insert into public.activity_events (aquarium_id, kind) values (new.id, 'recovery');
    end if;
    return null;
end;
$$;


ALTER FUNCTION "public"."recovery_activity"() OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."register_push_token"("p_token" "text") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
declare
    v_caller uuid := auth.uid();
begin
    if v_caller is null then
        raise exception using errcode = '42501', message = 'an account is required';
    end if;
    insert into public.device_push_tokens (token, account_id)
    values (p_token, v_caller)
    on conflict (token) do update set account_id = excluded.account_id, updated_at = pg_catalog.clock_timestamp();
    delete from public.device_push_tokens
    where account_id = v_caller and token in (
        select token from public.device_push_tokens where account_id = v_caller
        order by updated_at desc offset 10
    );
end;
$$;


ALTER FUNCTION "public"."register_push_token"("p_token" "text") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."register_revenuecat_customer"("p_account_id" "uuid", "p_app_user_id" "text") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $_$
begin
    if p_account_id is null or p_app_user_id is null or p_app_user_id !~ '^[0-9a-f]{64}$' then
        raise exception using errcode = '22023', message = 'invalid RevenueCat identity';
    end if;
    insert into public.revenuecat_customers(account_id, app_user_id)
    values (p_account_id, p_app_user_id) on conflict (account_id) do nothing;
    if not exists (select 1 from public.revenuecat_customers where account_id = p_account_id and app_user_id = p_app_user_id and not deletion_requested) then
        raise exception using errcode = '42501', message = 'RevenueCat identity cannot be replaced';
    end if;
end;
$_$;


ALTER FUNCTION "public"."register_revenuecat_customer"("p_account_id" "uuid", "p_app_user_id" "text") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."remove_aquarium_member"("p_aquarium_id" "uuid", "p_account_id" "uuid") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
begin
    if auth.uid() is null then
        raise exception using errcode = '28000', message = 'authentication required';
    end if;
    perform 1 from public.aquariums where id = p_aquarium_id and account_id = auth.uid() for update;
    if not found then
        raise exception using errcode = '42501', message = 'only the owner can remove a Member';
    end if;
    delete from public.aquarium_members
    where aquarium_id = p_aquarium_id and account_id = p_account_id and role = 'member';
    -- The link is reusable: left active, it would let the removed Member straight back in.
    delete from public.aquarium_invitations where aquarium_id = p_aquarium_id;
end;
$$;


ALTER FUNCTION "public"."remove_aquarium_member"("p_aquarium_id" "uuid", "p_account_id" "uuid") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."request_activity_delivery"() RETURNS "trigger"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
declare
    v_url text;
    v_secret text;
begin
    select decrypted_secret into v_url from vault.decrypted_secrets where name = 'aqualog_activity_push_url';
    select decrypted_secret into v_secret from vault.decrypted_secrets where name = 'aqualog_activity_push_secret';
    if v_url is null or v_secret is null then
        return null;
    end if;
    perform net.http_post(
        url := v_url,
        body := '{}'::jsonb,
        headers := jsonb_build_object('Content-Type', 'application/json', 'Authorization', 'Bearer ' || v_secret)
    );
    return null;
end;
$$;


ALTER FUNCTION "public"."request_activity_delivery"() OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."requesting_account"() RETURNS "uuid"
    LANGUAGE "sql" STABLE SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
    select u.id from auth.users u
    where u.id = coalesce(
        nullif(pg_catalog.current_setting('request.jwt.claims', true), '')::jsonb ->> 'sub',
        nullif(pg_catalog.current_setting('request.jwt.claim.sub', true), '')
    )::uuid;
$$;


ALTER FUNCTION "public"."requesting_account"() OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."revalidate_claimed_pro_purchase"("p_account_id" "uuid", "p_product_id" "text", "p_purchase_token_hash" "text", "p_active" boolean, "p_valid_until" timestamp with time zone, "p_latest_order_id" "text") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
declare
    new_status text := case
        when p_product_id = 'aqualog_pro_lifetime' and p_active and p_valid_until is null then 'active'
        when p_product_id = 'aqualog_pro_annual' and p_active and p_valid_until > clock_timestamp() then 'active'
        else 'inactive'
    end;
begin
    if p_account_id is null
       or p_product_id not in ('aqualog_pro_annual', 'aqualog_pro_lifetime')
       or p_purchase_token_hash = '' then
        raise exception using errcode = '22023', message = 'invalid entitlement revalidation';
    end if;
    update public.play_purchase_verifications
    set purchase_status = new_status, valid_until = p_valid_until,
        latest_order_id = p_latest_order_id, verified_at = now()
    where purchase_token_hash = p_purchase_token_hash
      and account_id = p_account_id and product_id = p_product_id;
    if not found then
        raise exception using errcode = '42501', message = 'purchase claim belongs to another account';
    end if;
    insert into public.pro_entitlements as entitlement (
        account_id, product_id, status, valid_until, verified_at, updated_at
    ) values (p_account_id, p_product_id, new_status, p_valid_until, now(), now())
    on conflict (account_id) do update set
        product_id = excluded.product_id, status = excluded.status,
        valid_until = excluded.valid_until, verified_at = excluded.verified_at, updated_at = now();
end;
$$;


ALTER FUNCTION "public"."revalidate_claimed_pro_purchase"("p_account_id" "uuid", "p_product_id" "text", "p_purchase_token_hash" "text", "p_active" boolean, "p_valid_until" timestamp with time zone, "p_latest_order_id" "text") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."revoke_aquarium_invitation"("p_aquarium_id" "uuid") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
begin
    if auth.uid() is null then
        raise exception using errcode = '28000', message = 'authentication required';
    end if;
    perform 1 from public.aquariums where id = p_aquarium_id and account_id = auth.uid() for update;
    if not found then
        raise exception using errcode = '42501', message = 'only the owner can revoke an invitation';
    end if;
    delete from public.aquarium_invitations where aquarium_id = p_aquarium_id;
end;
$$;


ALTER FUNCTION "public"."revoke_aquarium_invitation"("p_aquarium_id" "uuid") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."session_activity"() RETURNS "trigger"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
begin
    if new.deleted_at_epoch_millis is null and public.is_recent(new.occurred_at_epoch_millis) then
        perform public.record_activity(new.aquarium_id, public.requesting_account(), 'session');
    end if;
    return null;
end;
$$;


ALTER FUNCTION "public"."session_activity"() OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."set_activity_notifications"("p_aquarium_id" "uuid", "p_sessions" boolean, "p_tasks" boolean, "p_inhabitants" boolean, "p_muted_task_ids" "uuid"[]) RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
declare
    v_caller uuid := auth.uid();
begin
    if v_caller is null or not public.is_aquarium_participant(p_aquarium_id, v_caller) then
        raise exception using errcode = '42501', message = 'only a participant sets their notifications';
    end if;
    insert into public.activity_notification_settings (
        aquarium_id, account_id, sessions, tasks, inhabitants, muted_task_ids
    ) values (
        p_aquarium_id, v_caller, p_sessions, p_tasks, p_inhabitants,
        coalesce((select array_agg(distinct id) from unnest(p_muted_task_ids) as id where id is not null), '{}')
    )
    on conflict (aquarium_id, account_id) do update set
        sessions = excluded.sessions,
        tasks = excluded.tasks,
        inhabitants = excluded.inhabitants,
        muted_task_ids = excluded.muted_task_ids,
        updated_at = pg_catalog.clock_timestamp();
end;
$$;


ALTER FUNCTION "public"."set_activity_notifications"("p_aquarium_id" "uuid", "p_sessions" boolean, "p_tasks" boolean, "p_inhabitants" boolean, "p_muted_task_ids" "uuid"[]) OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."shares_an_aquarium_with"("p_account_id" "uuid") RETURNS boolean
    LANGUAGE "sql" STABLE SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
    select exists (
        select 1 from public.aquarium_members mine
        join public.aquarium_members theirs on theirs.aquarium_id = mine.aquarium_id
        where mine.account_id = (select auth.uid()) and theirs.account_id = p_account_id
    );
$$;


ALTER FUNCTION "public"."shares_an_aquarium_with"("p_account_id" "uuid") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."submit_anonymous_feedback"("feedback_install_id" "uuid", "feedback_message" "text", "feedback_kind" "text" DEFAULT 'other'::"text", "feedback_species_id" "text" DEFAULT NULL::"text", "feedback_app_version" "text" DEFAULT NULL::"text", "feedback_language" "text" DEFAULT NULL::"text") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $_$
begin
    if feedback_install_id is null
       or feedback_message is null or char_length(btrim(feedback_message)) not between 1 and 2000 or char_length(feedback_message) > 2000
       or feedback_kind is null or feedback_kind not in ('bug', 'translation', 'species', 'idea', 'other')
       or (feedback_species_id is not null and (feedback_species_id !~ '^[a-z0-9]+(-[a-z0-9]+)*$' or char_length(feedback_species_id) > 64))
       or (feedback_app_version is not null and char_length(feedback_app_version) > 32)
       or (feedback_language is not null and (feedback_language !~ '^[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8})*$' or char_length(feedback_language) not between 2 and 16)) then
        raise exception using errcode = '22023', message = 'invalid feedback';
    end if;
    perform pg_advisory_xact_lock(hashtextextended(feedback_install_id::text, 0));
    perform pg_advisory_xact_lock(hashtextextended('anonymous-feedback', 0));
    if (select count(*) from public.product_feedback
        where install_id = feedback_install_id and created_at > clock_timestamp() - interval '1 hour') >= 3
       or (select count(*) from public.product_feedback
        where account_id is null and created_at > clock_timestamp() - interval '1 hour') >= 100 then
        raise exception using errcode = 'P0001', message = 'feedback rate limit reached';
    end if;
    insert into public.product_feedback(install_id, message, kind, species_id, app_version, language)
    values (feedback_install_id, feedback_message, feedback_kind, feedback_species_id, feedback_app_version, feedback_language);
end;
$_$;


ALTER FUNCTION "public"."submit_anonymous_feedback"("feedback_install_id" "uuid", "feedback_message" "text", "feedback_kind" "text", "feedback_species_id" "text", "feedback_app_version" "text", "feedback_language" "text") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."submit_product_feedback"("feedback_message" "text", "feedback_kind" "text" DEFAULT 'other'::"text", "feedback_species_id" "text" DEFAULT NULL::"text", "feedback_app_version" "text" DEFAULT NULL::"text", "feedback_language" "text" DEFAULT NULL::"text") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $_$
declare
    caller uuid := auth.uid();
begin
    if caller is null then
        raise exception using errcode = '42501', message = 'authentication required';
    end if;
    if feedback_message is null or char_length(btrim(feedback_message)) not between 1 and 2000 or char_length(feedback_message) > 2000
       or feedback_kind is null or feedback_kind not in ('bug', 'translation', 'species', 'idea', 'other')
       or (feedback_species_id is not null and (feedback_species_id !~ '^[a-z0-9]+(-[a-z0-9]+)*$' or char_length(feedback_species_id) > 64))
       or (feedback_app_version is not null and char_length(feedback_app_version) > 32)
       or (feedback_language is not null and (feedback_language !~ '^[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8})*$' or char_length(feedback_language) not between 2 and 16)) then
        raise exception using errcode = '22023', message = 'invalid feedback';
    end if;
    perform pg_advisory_xact_lock(hashtextextended(caller::text, 0));
    if (select count(*) from public.product_feedback
        where account_id = caller and created_at > clock_timestamp() - interval '1 hour') >= 3 then
        raise exception using errcode = 'P0001', message = 'feedback rate limit reached';
    end if;
    insert into public.product_feedback(account_id, message, kind, species_id, app_version, language)
    values (caller, feedback_message, feedback_kind, feedback_species_id, feedback_app_version, feedback_language);
end;
$_$;


ALTER FUNCTION "public"."submit_product_feedback"("feedback_message" "text", "feedback_kind" "text", "feedback_species_id" "text", "feedback_app_version" "text", "feedback_language" "text") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."sync_revenuecat_entitlement"("p_account_id" "uuid", "p_app_user_id" "text", "p_product_id" "text", "p_valid_until" timestamp with time zone, "p_observed_at" timestamp with time zone) RETURNS "jsonb"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
declare
    last_observation timestamptz;
    stored public.pro_entitlements;
    new_status text;
begin
    if p_observed_at is null or p_observed_at > clock_timestamp() + interval '1 minute'
       or (p_product_id is not null and p_product_id not in ('aqualog_pro_annual', 'aqualog_pro_lifetime'))
       or (p_product_id = 'aqualog_pro_annual' and p_valid_until is null)
       or (p_product_id = 'aqualog_pro_lifetime' and p_valid_until is not null) then
        raise exception using errcode = '22023', message = 'invalid RevenueCat entitlement';
    end if;
    select observed_at into last_observation from public.revenuecat_customers
    where account_id = p_account_id and app_user_id = p_app_user_id and not deletion_requested for update;
    if not found then
        raise exception using errcode = '42501', message = 'unregistered RevenueCat account';
    end if;
    if last_observation is null or p_observed_at >= last_observation then
        if p_product_id is null then
            update public.pro_entitlements set status = 'inactive', verified_at = now(), updated_at = now()
            where account_id = p_account_id;
        else
            new_status := case when p_product_id = 'aqualog_pro_lifetime' or p_valid_until > clock_timestamp()
                then 'active' else 'inactive' end;
            insert into public.pro_entitlements(account_id, product_id, status, valid_until, verified_at, updated_at)
            values(p_account_id, p_product_id, new_status, p_valid_until, now(), now())
            on conflict(account_id) do update set product_id = excluded.product_id, status = excluded.status,
                valid_until = excluded.valid_until, verified_at = now(), updated_at = now();
        end if;
        update public.revenuecat_customers set observed_at = p_observed_at where account_id = p_account_id;
    end if;
    -- Return the latest database state, including when an older HTTP response was discarded.
    select * into stored from public.pro_entitlements where account_id = p_account_id;
    if not found or stored.status <> 'active'
       or (stored.product_id = 'aqualog_pro_annual' and stored.valid_until <= clock_timestamp()) then
        return jsonb_build_object('active', false);
    end if;
    return jsonb_build_object('active', true, 'productId', stored.product_id,
        'validUntilEpochMillis', case when stored.valid_until is null then null
            else floor(extract(epoch from stored.valid_until) * 1000)::bigint end);
end;
$$;


ALTER FUNCTION "public"."sync_revenuecat_entitlement"("p_account_id" "uuid", "p_app_user_id" "text", "p_product_id" "text", "p_valid_until" timestamp with time zone, "p_observed_at" timestamp with time zone) OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."task_activity"() RETURNS "trigger"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
begin
    if new.resolution = 'completed'
        and (tg_op = 'INSERT' or old.resolution is distinct from 'completed')
        and new.deleted_at_epoch_millis is null
        and public.is_recent(new.resolved_at_epoch_millis) then
        perform public.record_activity(new.aquarium_id, new.resolved_by, 'task', new.task_id, new.title);
    end if;
    return null;
end;
$$;


ALTER FUNCTION "public"."task_activity"() OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."track_occurrence_resolver"() RETURNS "trigger"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
declare
    v_requester uuid;
begin
    if new.resolution is null then
        new.resolved_by := null;
        return new;
    end if;
    if tg_op = 'UPDATE'
        and new.resolution is not distinct from old.resolution
        and new.resolved_at_epoch_millis is not distinct from old.resolved_at_epoch_millis then
        return new;
    end if;
    v_requester := coalesce(
        nullif(pg_catalog.current_setting('request.jwt.claims', true), '')::jsonb ->> 'sub',
        nullif(pg_catalog.current_setting('request.jwt.claim.sub', true), '')
    )::uuid;
    new.resolved_by := (select u.id from auth.users u where u.id = v_requester);
    return new;
end;
$$;


ALTER FUNCTION "public"."track_occurrence_resolver"() OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."unregister_push_token"("p_token" "text") RETURNS "void"
    LANGUAGE "sql" SECURITY DEFINER
    SET "search_path" TO ''
    AS $$
    delete from public.device_push_tokens where token = p_token and account_id = auth.uid();
$$;


ALTER FUNCTION "public"."unregister_push_token"("p_token" "text") OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."account_deletion_receipts" (
    "account_id" "uuid" NOT NULL,
    "operation_key" "text" NOT NULL,
    "completed_at" timestamp with time zone DEFAULT "clock_timestamp"() NOT NULL
);


ALTER TABLE "public"."account_deletion_receipts" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."activity_events" (
    "id" bigint NOT NULL,
    "aquarium_id" "uuid" NOT NULL,
    "actor_id" "uuid",
    "kind" "text" NOT NULL,
    "task_id" "uuid",
    "title" "text",
    "species_id" "text",
    "custom_name" "text",
    "animals" integer,
    "created_at" timestamp with time zone DEFAULT "clock_timestamp"() NOT NULL,
    CONSTRAINT "activity_events_kind_check" CHECK (("kind" = ANY (ARRAY['session'::"text", 'task'::"text", 'inhabitants_added'::"text", 'inhabitants_removed'::"text", 'recovery'::"text"])))
);


ALTER TABLE "public"."activity_events" OWNER TO "postgres";


ALTER TABLE "public"."activity_events" ALTER COLUMN "id" ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME "public"."activity_events_id_seq"
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);



CREATE TABLE IF NOT EXISTS "public"."activity_notification_settings" (
    "aquarium_id" "uuid" NOT NULL,
    "account_id" "uuid" NOT NULL,
    "sessions" boolean DEFAULT true NOT NULL,
    "tasks" boolean DEFAULT true NOT NULL,
    "inhabitants" boolean DEFAULT true NOT NULL,
    "muted_task_ids" "uuid"[] DEFAULT '{}'::"uuid"[] NOT NULL,
    "updated_at" timestamp with time zone DEFAULT "clock_timestamp"() NOT NULL,
    CONSTRAINT "activity_notification_settings_muted_task_ids_check" CHECK (("cardinality"("muted_task_ids") <= 500))
);


ALTER TABLE "public"."activity_notification_settings" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."aquarium_invitations" (
    "aquarium_id" "uuid" NOT NULL,
    "token_hash" "bytea" NOT NULL,
    "created_at" timestamp with time zone DEFAULT "clock_timestamp"() NOT NULL,
    "expires_at" timestamp with time zone NOT NULL
);


ALTER TABLE "public"."aquarium_invitations" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."aquarium_members" (
    "aquarium_id" "uuid" NOT NULL,
    "account_id" "uuid" NOT NULL,
    "role" "text" NOT NULL,
    "joined_at" timestamp with time zone DEFAULT "clock_timestamp"() NOT NULL,
    CONSTRAINT "aquarium_members_role_check" CHECK (("role" = ANY (ARRAY['owner'::"text", 'member'::"text"])))
);


ALTER TABLE "public"."aquarium_members" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."device_push_tokens" (
    "token" "text" NOT NULL,
    "account_id" "uuid" NOT NULL,
    "updated_at" timestamp with time zone DEFAULT "clock_timestamp"() NOT NULL,
    CONSTRAINT "device_push_tokens_token_check" CHECK ((("char_length"("token") >= 1) AND ("char_length"("token") <= 4096)))
);


ALTER TABLE "public"."device_push_tokens" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."inhabitants" (
    "id" "uuid" NOT NULL,
    "account_id" "uuid" NOT NULL,
    "aquarium_id" "uuid" NOT NULL,
    "species_id" "text",
    "custom_name" "text",
    "family" "text" NOT NULL,
    "count" integer NOT NULL,
    "added_at_epoch_millis" bigint NOT NULL,
    "removed_at_epoch_millis" bigint,
    "server_version" bigint DEFAULT 1 NOT NULL,
    "client_updated_at_epoch_millis" bigint DEFAULT 0 NOT NULL,
    "server_updated_at_epoch_millis" bigint DEFAULT ((EXTRACT(epoch FROM "clock_timestamp"()) * (1000)::numeric))::bigint NOT NULL,
    "deleted_at_epoch_millis" bigint,
    "last_operation_key" "text" DEFAULT ''::"text" NOT NULL,
    CONSTRAINT "inhabitants_count_check" CHECK (("count" > 0)),
    CONSTRAINT "inhabitants_species_or_custom_name" CHECK ((("species_id" IS NOT NULL) OR (NULLIF("btrim"("custom_name"), ''::"text") IS NOT NULL)))
);


ALTER TABLE "public"."inhabitants" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."logsnag_deliveries" (
    "event_hash" "text" NOT NULL,
    "status" "text" DEFAULT 'pending'::"text" NOT NULL,
    "lease_until" timestamp with time zone,
    CONSTRAINT "logsnag_deliveries_event_hash_check" CHECK (("event_hash" ~ '^[0-9a-f]{64}$'::"text")),
    CONSTRAINT "logsnag_deliveries_status_check" CHECK (("status" = ANY (ARRAY['pending'::"text", 'sent'::"text"])))
);


ALTER TABLE "public"."logsnag_deliveries" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."maintenance_actions" (
    "id" "uuid" NOT NULL,
    "account_id" "uuid" NOT NULL,
    "session_id" "uuid" NOT NULL,
    "type" "text" NOT NULL,
    "quantity" double precision,
    "unit" "text",
    "product" "text",
    "server_version" bigint DEFAULT 1 NOT NULL,
    "client_updated_at_epoch_millis" bigint DEFAULT 0 NOT NULL,
    "server_updated_at_epoch_millis" bigint DEFAULT ((EXTRACT(epoch FROM "clock_timestamp"()) * (1000)::numeric))::bigint NOT NULL,
    "deleted_at_epoch_millis" bigint,
    "last_operation_key" "text" DEFAULT ''::"text" NOT NULL,
    "created_by" "uuid"
);


ALTER TABLE "public"."maintenance_actions" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."measurements" (
    "id" "uuid" NOT NULL,
    "account_id" "uuid" NOT NULL,
    "session_id" "uuid" NOT NULL,
    "parameter_definition_id" "uuid" NOT NULL,
    "value" double precision NOT NULL,
    "server_version" bigint DEFAULT 1 NOT NULL,
    "client_updated_at_epoch_millis" bigint DEFAULT 0 NOT NULL,
    "server_updated_at_epoch_millis" bigint DEFAULT ((EXTRACT(epoch FROM "clock_timestamp"()) * (1000)::numeric))::bigint NOT NULL,
    "deleted_at_epoch_millis" bigint,
    "last_operation_key" "text" DEFAULT ''::"text" NOT NULL,
    "created_by" "uuid"
);


ALTER TABLE "public"."measurements" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."parameter_definitions" (
    "id" "uuid" NOT NULL,
    "account_id" "uuid" NOT NULL,
    "aquarium_id" "uuid" NOT NULL,
    "parameter" "text" NOT NULL,
    "is_active" boolean NOT NULL,
    "position" integer NOT NULL,
    "unit" "text" NOT NULL,
    "precision" integer NOT NULL,
    "indicative_minimum" double precision,
    "indicative_maximum" double precision,
    "server_version" bigint DEFAULT 1 NOT NULL,
    "client_updated_at_epoch_millis" bigint DEFAULT 0 NOT NULL,
    "server_updated_at_epoch_millis" bigint DEFAULT ((EXTRACT(epoch FROM "clock_timestamp"()) * (1000)::numeric))::bigint NOT NULL,
    "deleted_at_epoch_millis" bigint,
    "last_operation_key" "text" DEFAULT ''::"text" NOT NULL,
    "analysis_interval_days" integer,
    CONSTRAINT "parameter_definitions_analysis_interval_days_check" CHECK ((("analysis_interval_days" IS NULL) OR ("analysis_interval_days" > 0))),
    CONSTRAINT "parameter_definitions_position_check" CHECK (("position" >= 0)),
    CONSTRAINT "parameter_definitions_precision_check" CHECK ((("precision" >= 0) AND ("precision" <= 3)))
);


ALTER TABLE "public"."parameter_definitions" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."play_purchase_verifications" (
    "purchase_token_hash" "text" NOT NULL,
    "account_id" "uuid" NOT NULL,
    "product_id" "text" NOT NULL,
    "purchase_status" "text" NOT NULL,
    "valid_until" timestamp with time zone,
    "latest_order_id" "text",
    "verified_at" timestamp with time zone DEFAULT "now"() NOT NULL,
    "purchase_token_ciphertext" "text",
    CONSTRAINT "play_purchase_verifications_purchase_status_check" CHECK (("purchase_status" = ANY (ARRAY['active'::"text", 'inactive'::"text"])))
);


ALTER TABLE "public"."play_purchase_verifications" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."pro_entitlements" (
    "account_id" "uuid" NOT NULL,
    "product_id" "text" NOT NULL,
    "status" "text" NOT NULL,
    "valid_until" timestamp with time zone,
    "verified_at" timestamp with time zone DEFAULT "now"() NOT NULL,
    "updated_at" timestamp with time zone DEFAULT "now"() NOT NULL,
    CONSTRAINT "pro_entitlements_status_check" CHECK (("status" = ANY (ARRAY['active'::"text", 'inactive'::"text"])))
);


ALTER TABLE "public"."pro_entitlements" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."product_feedback" (
    "id" bigint NOT NULL,
    "account_id" "uuid",
    "message" "text" NOT NULL,
    "created_at" timestamp with time zone DEFAULT "clock_timestamp"() NOT NULL,
    "kind" "text" DEFAULT 'other'::"text" NOT NULL,
    "species_id" "text",
    "app_version" "text",
    "language" "text",
    "install_id" "uuid",
    CONSTRAINT "product_feedback_app_version_check" CHECK (("char_length"("app_version") <= 32)),
    CONSTRAINT "product_feedback_author_check" CHECK (("num_nonnulls"("account_id", "install_id") = 1)),
    CONSTRAINT "product_feedback_kind_check" CHECK (("kind" = ANY (ARRAY['bug'::"text", 'translation'::"text", 'species'::"text", 'idea'::"text", 'other'::"text"]))),
    CONSTRAINT "product_feedback_language_check" CHECK ((("language" ~ '^[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8})*$'::"text") AND (("char_length"("language") >= 2) AND ("char_length"("language") <= 16)))),
    CONSTRAINT "product_feedback_message_check" CHECK ((("char_length"("message") >= 1) AND ("char_length"("message") <= 2000))),
    CONSTRAINT "product_feedback_species_id_check" CHECK ((("species_id" ~ '^[a-z0-9]+(-[a-z0-9]+)*$'::"text") AND ("char_length"("species_id") <= 64)))
);


ALTER TABLE "public"."product_feedback" OWNER TO "postgres";


ALTER TABLE "public"."product_feedback" ALTER COLUMN "id" ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME "public"."product_feedback_id_seq"
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);



CREATE TABLE IF NOT EXISTS "public"."profiles" (
    "account_id" "uuid" NOT NULL,
    "display_name" "text" NOT NULL,
    "updated_at" timestamp with time zone DEFAULT "clock_timestamp"() NOT NULL,
    CONSTRAINT "profiles_display_name_check" CHECK ((("char_length"("btrim"("display_name")) >= 1) AND ("char_length"("btrim"("display_name")) <= 40)))
);


ALTER TABLE "public"."profiles" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."revenuecat_customers" (
    "account_id" "uuid" NOT NULL,
    "app_user_id" "text" NOT NULL,
    "deletion_requested" boolean DEFAULT false NOT NULL,
    "observed_at" timestamp with time zone,
    CONSTRAINT "revenuecat_customers_app_user_id_check" CHECK (("app_user_id" ~ '^[0-9a-f]{64}$'::"text"))
);


ALTER TABLE "public"."revenuecat_customers" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."session_events" (
    "id" "uuid" NOT NULL,
    "account_id" "uuid" NOT NULL,
    "session_id" "uuid" NOT NULL,
    "type" "text" NOT NULL,
    "note" "text" NOT NULL,
    "server_version" bigint DEFAULT 1 NOT NULL,
    "client_updated_at_epoch_millis" bigint DEFAULT 0 NOT NULL,
    "server_updated_at_epoch_millis" bigint DEFAULT ((EXTRACT(epoch FROM "clock_timestamp"()) * (1000)::numeric))::bigint NOT NULL,
    "deleted_at_epoch_millis" bigint,
    "last_operation_key" "text" DEFAULT ''::"text" NOT NULL,
    "created_by" "uuid"
);


ALTER TABLE "public"."session_events" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."sessions" (
    "id" "uuid" NOT NULL,
    "account_id" "uuid" NOT NULL,
    "aquarium_id" "uuid" NOT NULL,
    "occurred_at_epoch_millis" bigint NOT NULL,
    "created_at_epoch_millis" bigint NOT NULL,
    "server_version" bigint DEFAULT 1 NOT NULL,
    "client_updated_at_epoch_millis" bigint DEFAULT 0 NOT NULL,
    "server_updated_at_epoch_millis" bigint DEFAULT ((EXTRACT(epoch FROM "clock_timestamp"()) * (1000)::numeric))::bigint NOT NULL,
    "deleted_at_epoch_millis" bigint,
    "last_operation_key" "text" DEFAULT ''::"text" NOT NULL,
    "created_by" "uuid"
);


ALTER TABLE "public"."sessions" OWNER TO "postgres";


CREATE SEQUENCE IF NOT EXISTS "public"."sync_acceptance_order_seq"
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


ALTER SEQUENCE "public"."sync_acceptance_order_seq" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."sync_operation_receipts" (
    "account_id" "uuid" NOT NULL,
    "operation_key" "text" NOT NULL,
    "accepted_at" timestamp with time zone DEFAULT "clock_timestamp"() NOT NULL,
    "entity_type" "text",
    "entity_id" "uuid",
    "base_server_version" bigint,
    "assigned_server_version" bigint,
    "conflicted" boolean DEFAULT false NOT NULL
);


ALTER TABLE "public"."sync_operation_receipts" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."task_occurrences" (
    "id" "uuid" NOT NULL,
    "account_id" "uuid" NOT NULL,
    "task_id" "uuid" NOT NULL,
    "aquarium_id" "uuid" NOT NULL,
    "title" "text" NOT NULL,
    "due_year" integer NOT NULL,
    "due_month" integer NOT NULL,
    "due_day" integer NOT NULL,
    "minute_of_day" integer,
    "time_zone_id" "text" NOT NULL,
    "resolution" "text",
    "resolved_at_epoch_millis" bigint,
    "maintenance_action_type" "text",
    "server_version" bigint DEFAULT 1 NOT NULL,
    "client_updated_at_epoch_millis" bigint DEFAULT 0 NOT NULL,
    "server_updated_at_epoch_millis" bigint DEFAULT ((EXTRACT(epoch FROM "clock_timestamp"()) * (1000)::numeric))::bigint NOT NULL,
    "deleted_at_epoch_millis" bigint,
    "last_operation_key" "text" DEFAULT ''::"text" NOT NULL,
    "created_by" "uuid",
    "resolved_by" "uuid",
    CONSTRAINT "task_occurrences_check" CHECK ((("resolution" IS NULL) = ("resolved_at_epoch_millis" IS NULL))),
    CONSTRAINT "task_occurrences_due_day_check" CHECK ((("due_day" >= 1) AND ("due_day" <= 31))),
    CONSTRAINT "task_occurrences_due_month_check" CHECK ((("due_month" >= 1) AND ("due_month" <= 12))),
    CONSTRAINT "task_occurrences_minute_of_day_check" CHECK ((("minute_of_day" >= 0) AND ("minute_of_day" <= 1439))),
    CONSTRAINT "task_occurrences_resolution_check" CHECK (("resolution" = ANY (ARRAY['completed'::"text", 'postponed'::"text", 'ignored'::"text"]))),
    CONSTRAINT "task_occurrences_time_zone_id_check" CHECK ((NULLIF("btrim"("time_zone_id"), ''::"text") IS NOT NULL))
);


ALTER TABLE "public"."task_occurrences" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."tasks" (
    "id" "uuid" NOT NULL,
    "account_id" "uuid" NOT NULL,
    "aquarium_id" "uuid" NOT NULL,
    "title" "text" NOT NULL,
    "recurrence" "text" NOT NULL,
    "monthly_anchor_day" integer NOT NULL,
    "maintenance_action_type" "text",
    "server_version" bigint DEFAULT 1 NOT NULL,
    "client_updated_at_epoch_millis" bigint DEFAULT 0 NOT NULL,
    "server_updated_at_epoch_millis" bigint DEFAULT ((EXTRACT(epoch FROM "clock_timestamp"()) * (1000)::numeric))::bigint NOT NULL,
    "deleted_at_epoch_millis" bigint,
    "last_operation_key" "text" DEFAULT ''::"text" NOT NULL,
    "interval_days" integer,
    "counts_from" "text" DEFAULT 'due'::"text" NOT NULL,
    "created_by" "uuid",
    CONSTRAINT "tasks_counts_from_check" CHECK (("counts_from" = ANY (ARRAY['due'::"text", 'done'::"text"]))),
    CONSTRAINT "tasks_interval_days_check" CHECK ((("interval_days" >= 2) AND ("interval_days" <= 60))),
    CONSTRAINT "tasks_interval_matches_recurrence" CHECK ((("recurrence" = 'every_n_days'::"text") = ("interval_days" IS NOT NULL))),
    CONSTRAINT "tasks_monthly_anchor_day_check" CHECK ((("monthly_anchor_day" >= 1) AND ("monthly_anchor_day" <= 31))),
    CONSTRAINT "tasks_recurrence_check" CHECK (("recurrence" = ANY (ARRAY['once'::"text", 'daily'::"text", 'weekly'::"text", 'monthly'::"text", 'every_n_days'::"text"]))),
    CONSTRAINT "tasks_title_check" CHECK ((NULLIF("btrim"("title"), ''::"text") IS NOT NULL))
);


ALTER TABLE "public"."tasks" OWNER TO "postgres";


ALTER TABLE ONLY "public"."account_deletion_receipts"
    ADD CONSTRAINT "account_deletion_receipts_pkey" PRIMARY KEY ("account_id", "operation_key");



ALTER TABLE ONLY "public"."activity_events"
    ADD CONSTRAINT "activity_events_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."activity_notification_settings"
    ADD CONSTRAINT "activity_notification_settings_pkey" PRIMARY KEY ("aquarium_id", "account_id");



ALTER TABLE ONLY "public"."aquarium_invitations"
    ADD CONSTRAINT "aquarium_invitations_pkey" PRIMARY KEY ("aquarium_id");



ALTER TABLE ONLY "public"."aquarium_invitations"
    ADD CONSTRAINT "aquarium_invitations_token_hash_key" UNIQUE ("token_hash");



ALTER TABLE ONLY "public"."aquarium_members"
    ADD CONSTRAINT "aquarium_members_pkey" PRIMARY KEY ("aquarium_id", "account_id");



ALTER TABLE ONLY "public"."aquariums"
    ADD CONSTRAINT "aquariums_account_id_id_key" UNIQUE ("account_id", "id");



ALTER TABLE ONLY "public"."aquariums"
    ADD CONSTRAINT "aquariums_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."device_push_tokens"
    ADD CONSTRAINT "device_push_tokens_pkey" PRIMARY KEY ("token");



ALTER TABLE ONLY "public"."inhabitants"
    ADD CONSTRAINT "inhabitants_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."logsnag_deliveries"
    ADD CONSTRAINT "logsnag_deliveries_pkey" PRIMARY KEY ("event_hash");



ALTER TABLE ONLY "public"."maintenance_actions"
    ADD CONSTRAINT "maintenance_actions_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."measurements"
    ADD CONSTRAINT "measurements_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."parameter_definitions"
    ADD CONSTRAINT "parameter_definitions_account_id_id_key" UNIQUE ("account_id", "id");



ALTER TABLE ONLY "public"."parameter_definitions"
    ADD CONSTRAINT "parameter_definitions_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."play_purchase_verifications"
    ADD CONSTRAINT "play_purchase_verifications_pkey" PRIMARY KEY ("purchase_token_hash");



ALTER TABLE ONLY "public"."pro_entitlements"
    ADD CONSTRAINT "pro_entitlements_pkey" PRIMARY KEY ("account_id");



ALTER TABLE ONLY "public"."product_feedback"
    ADD CONSTRAINT "product_feedback_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."profiles"
    ADD CONSTRAINT "profiles_pkey" PRIMARY KEY ("account_id");



ALTER TABLE ONLY "public"."revenuecat_customers"
    ADD CONSTRAINT "revenuecat_customers_app_user_id_key" UNIQUE ("app_user_id");



ALTER TABLE ONLY "public"."revenuecat_customers"
    ADD CONSTRAINT "revenuecat_customers_pkey" PRIMARY KEY ("account_id");



ALTER TABLE ONLY "public"."session_events"
    ADD CONSTRAINT "session_events_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."sessions"
    ADD CONSTRAINT "sessions_account_id_id_key" UNIQUE ("account_id", "id");



ALTER TABLE ONLY "public"."sessions"
    ADD CONSTRAINT "sessions_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."sync_operation_receipts"
    ADD CONSTRAINT "sync_operation_receipts_pkey" PRIMARY KEY ("account_id", "operation_key");



ALTER TABLE ONLY "public"."task_occurrences"
    ADD CONSTRAINT "task_occurrences_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."tasks"
    ADD CONSTRAINT "tasks_account_id_id_key" UNIQUE ("account_id", "id");



ALTER TABLE ONLY "public"."tasks"
    ADD CONSTRAINT "tasks_pkey" PRIMARY KEY ("id");



CREATE INDEX "activity_notification_settings_by_account" ON "public"."activity_notification_settings" USING "btree" ("account_id");



CREATE INDEX "aquarium_members_by_account" ON "public"."aquarium_members" USING "btree" ("account_id");



CREATE UNIQUE INDEX "aquarium_members_one_owner" ON "public"."aquarium_members" USING "btree" ("aquarium_id") WHERE ("role" = 'owner'::"text");



CREATE INDEX "device_push_tokens_by_account" ON "public"."device_push_tokens" USING "btree" ("account_id");



CREATE INDEX "product_feedback_install_created_idx" ON "public"."product_feedback" USING "btree" ("install_id", "created_at") WHERE ("install_id" IS NOT NULL);



CREATE OR REPLACE TRIGGER "activity_events_request_delivery" AFTER INSERT ON "public"."activity_events" FOR EACH STATEMENT EXECUTE FUNCTION "public"."request_activity_delivery"();



CREATE OR REPLACE TRIGGER "aquarium_members_abandoned" AFTER DELETE ON "public"."aquarium_members" FOR EACH ROW EXECUTE FUNCTION "public"."delete_abandoned_aquarium"();



CREATE OR REPLACE TRIGGER "aquarium_members_participant_limit" BEFORE INSERT ON "public"."aquarium_members" FOR EACH ROW EXECUTE FUNCTION "public"."enforce_aquarium_participant_limit"();



CREATE OR REPLACE TRIGGER "aquariums_owner_membership" AFTER INSERT ON "public"."aquariums" FOR EACH ROW EXECUTE FUNCTION "public"."add_aquarium_owner_membership"();



CREATE OR REPLACE TRIGGER "aquariums_recovery_activity" AFTER UPDATE OF "awaiting_recovery_since" ON "public"."aquariums" FOR EACH ROW EXECUTE FUNCTION "public"."recovery_activity"();



CREATE OR REPLACE TRIGGER "inhabitants_activity" AFTER INSERT OR UPDATE ON "public"."inhabitants" FOR EACH ROW EXECUTE FUNCTION "public"."inhabitant_activity"();



CREATE OR REPLACE TRIGGER "maintenance_actions_default_created_by" BEFORE INSERT ON "public"."maintenance_actions" FOR EACH ROW EXECUTE FUNCTION "public"."default_created_by"();



CREATE OR REPLACE TRIGGER "measurements_default_created_by" BEFORE INSERT ON "public"."measurements" FOR EACH ROW EXECUTE FUNCTION "public"."default_created_by"();



CREATE OR REPLACE TRIGGER "session_events_default_created_by" BEFORE INSERT ON "public"."session_events" FOR EACH ROW EXECUTE FUNCTION "public"."default_created_by"();



CREATE OR REPLACE TRIGGER "sessions_activity" AFTER INSERT ON "public"."sessions" FOR EACH ROW EXECUTE FUNCTION "public"."session_activity"();



CREATE OR REPLACE TRIGGER "sessions_default_created_by" BEFORE INSERT ON "public"."sessions" FOR EACH ROW EXECUTE FUNCTION "public"."default_created_by"();



CREATE OR REPLACE TRIGGER "task_occurrences_activity" AFTER INSERT OR UPDATE ON "public"."task_occurrences" FOR EACH ROW EXECUTE FUNCTION "public"."task_activity"();



CREATE OR REPLACE TRIGGER "task_occurrences_default_created_by" BEFORE INSERT ON "public"."task_occurrences" FOR EACH ROW EXECUTE FUNCTION "public"."default_created_by"();



CREATE OR REPLACE TRIGGER "task_occurrences_track_resolver" BEFORE INSERT OR UPDATE ON "public"."task_occurrences" FOR EACH ROW EXECUTE FUNCTION "public"."track_occurrence_resolver"();



CREATE OR REPLACE TRIGGER "tasks_default_created_by" BEFORE INSERT ON "public"."tasks" FOR EACH ROW EXECUTE FUNCTION "public"."default_created_by"();



ALTER TABLE ONLY "public"."activity_events"
    ADD CONSTRAINT "activity_events_actor_id_fkey" FOREIGN KEY ("actor_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."activity_events"
    ADD CONSTRAINT "activity_events_aquarium_id_fkey" FOREIGN KEY ("aquarium_id") REFERENCES "public"."aquariums"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."activity_notification_settings"
    ADD CONSTRAINT "activity_notification_settings_aquarium_id_account_id_fkey" FOREIGN KEY ("aquarium_id", "account_id") REFERENCES "public"."aquarium_members"("aquarium_id", "account_id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."aquarium_invitations"
    ADD CONSTRAINT "aquarium_invitations_aquarium_id_fkey" FOREIGN KEY ("aquarium_id") REFERENCES "public"."aquariums"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."aquarium_members"
    ADD CONSTRAINT "aquarium_members_account_id_fkey" FOREIGN KEY ("account_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."aquarium_members"
    ADD CONSTRAINT "aquarium_members_aquarium_id_fkey" FOREIGN KEY ("aquarium_id") REFERENCES "public"."aquariums"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."device_push_tokens"
    ADD CONSTRAINT "device_push_tokens_account_id_fkey" FOREIGN KEY ("account_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."inhabitants"
    ADD CONSTRAINT "inhabitants_account_id_aquarium_id_fkey" FOREIGN KEY ("account_id", "aquarium_id") REFERENCES "public"."aquariums"("account_id", "id") ON DELETE CASCADE DEFERRABLE;



ALTER TABLE ONLY "public"."maintenance_actions"
    ADD CONSTRAINT "maintenance_actions_account_id_session_id_fkey" FOREIGN KEY ("account_id", "session_id") REFERENCES "public"."sessions"("account_id", "id") ON DELETE CASCADE DEFERRABLE;



ALTER TABLE ONLY "public"."maintenance_actions"
    ADD CONSTRAINT "maintenance_actions_created_by_fkey" FOREIGN KEY ("created_by") REFERENCES "auth"."users"("id") ON DELETE SET NULL;



ALTER TABLE ONLY "public"."measurements"
    ADD CONSTRAINT "measurements_account_id_parameter_definition_id_fkey" FOREIGN KEY ("account_id", "parameter_definition_id") REFERENCES "public"."parameter_definitions"("account_id", "id") ON DELETE CASCADE DEFERRABLE;



ALTER TABLE ONLY "public"."measurements"
    ADD CONSTRAINT "measurements_account_id_session_id_fkey" FOREIGN KEY ("account_id", "session_id") REFERENCES "public"."sessions"("account_id", "id") ON DELETE CASCADE DEFERRABLE;



ALTER TABLE ONLY "public"."measurements"
    ADD CONSTRAINT "measurements_created_by_fkey" FOREIGN KEY ("created_by") REFERENCES "auth"."users"("id") ON DELETE SET NULL;



ALTER TABLE ONLY "public"."parameter_definitions"
    ADD CONSTRAINT "parameter_definitions_account_id_aquarium_id_fkey" FOREIGN KEY ("account_id", "aquarium_id") REFERENCES "public"."aquariums"("account_id", "id") ON DELETE CASCADE DEFERRABLE;



ALTER TABLE ONLY "public"."play_purchase_verifications"
    ADD CONSTRAINT "play_purchase_verifications_account_id_fkey" FOREIGN KEY ("account_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."pro_entitlements"
    ADD CONSTRAINT "pro_entitlements_account_id_fkey" FOREIGN KEY ("account_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."product_feedback"
    ADD CONSTRAINT "product_feedback_account_id_fkey" FOREIGN KEY ("account_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."profiles"
    ADD CONSTRAINT "profiles_account_id_fkey" FOREIGN KEY ("account_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."revenuecat_customers"
    ADD CONSTRAINT "revenuecat_customers_account_id_fkey" FOREIGN KEY ("account_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."session_events"
    ADD CONSTRAINT "session_events_account_id_session_id_fkey" FOREIGN KEY ("account_id", "session_id") REFERENCES "public"."sessions"("account_id", "id") ON DELETE CASCADE DEFERRABLE;



ALTER TABLE ONLY "public"."session_events"
    ADD CONSTRAINT "session_events_created_by_fkey" FOREIGN KEY ("created_by") REFERENCES "auth"."users"("id") ON DELETE SET NULL;



ALTER TABLE ONLY "public"."sessions"
    ADD CONSTRAINT "sessions_account_id_aquarium_id_fkey" FOREIGN KEY ("account_id", "aquarium_id") REFERENCES "public"."aquariums"("account_id", "id") ON DELETE CASCADE DEFERRABLE;



ALTER TABLE ONLY "public"."sessions"
    ADD CONSTRAINT "sessions_created_by_fkey" FOREIGN KEY ("created_by") REFERENCES "auth"."users"("id") ON DELETE SET NULL;



ALTER TABLE ONLY "public"."task_occurrences"
    ADD CONSTRAINT "task_occurrences_account_id_aquarium_id_fkey" FOREIGN KEY ("account_id", "aquarium_id") REFERENCES "public"."aquariums"("account_id", "id") ON DELETE CASCADE DEFERRABLE;



ALTER TABLE ONLY "public"."task_occurrences"
    ADD CONSTRAINT "task_occurrences_account_id_task_id_fkey" FOREIGN KEY ("account_id", "task_id") REFERENCES "public"."tasks"("account_id", "id") ON DELETE CASCADE DEFERRABLE;



ALTER TABLE ONLY "public"."task_occurrences"
    ADD CONSTRAINT "task_occurrences_created_by_fkey" FOREIGN KEY ("created_by") REFERENCES "auth"."users"("id") ON DELETE SET NULL;



ALTER TABLE ONLY "public"."task_occurrences"
    ADD CONSTRAINT "task_occurrences_resolved_by_fkey" FOREIGN KEY ("resolved_by") REFERENCES "auth"."users"("id") ON DELETE SET NULL;



ALTER TABLE ONLY "public"."tasks"
    ADD CONSTRAINT "tasks_account_id_aquarium_id_fkey" FOREIGN KEY ("account_id", "aquarium_id") REFERENCES "public"."aquariums"("account_id", "id") ON DELETE CASCADE DEFERRABLE;



ALTER TABLE ONLY "public"."tasks"
    ADD CONSTRAINT "tasks_created_by_fkey" FOREIGN KEY ("created_by") REFERENCES "auth"."users"("id") ON DELETE SET NULL;



ALTER TABLE "public"."account_deletion_receipts" ENABLE ROW LEVEL SECURITY;


CREATE POLICY "accounts create their profile" ON "public"."profiles" FOR INSERT TO "authenticated" WITH CHECK (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "accounts read their profile and their fellow participants'" ON "public"."profiles" FOR SELECT TO "authenticated" USING ((("account_id" = ( SELECT "auth"."uid"() AS "uid")) OR "public"."shares_an_aquarium_with"("account_id")));



CREATE POLICY "accounts update their profile" ON "public"."profiles" FOR UPDATE TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid"))) WITH CHECK (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



ALTER TABLE "public"."activity_events" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."activity_notification_settings" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."aquarium_invitations" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."aquarium_members" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."aquariums" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."device_push_tokens" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."inhabitants" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."logsnag_deliveries" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."maintenance_actions" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."measurements" ENABLE ROW LEVEL SECURITY;


CREATE POLICY "owners delete their maintenance actions" ON "public"."maintenance_actions" FOR DELETE TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners delete their measurements" ON "public"."measurements" FOR DELETE TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners delete their session events" ON "public"."session_events" FOR DELETE TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners insert their aquariums" ON "public"."aquariums" FOR INSERT TO "authenticated" WITH CHECK (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners insert their maintenance actions" ON "public"."maintenance_actions" FOR INSERT TO "authenticated" WITH CHECK (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners insert their measurements" ON "public"."measurements" FOR INSERT TO "authenticated" WITH CHECK (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners insert their parameter definitions" ON "public"."parameter_definitions" FOR INSERT TO "authenticated" WITH CHECK (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners insert their session events" ON "public"."session_events" FOR INSERT TO "authenticated" WITH CHECK (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners insert their sessions" ON "public"."sessions" FOR INSERT TO "authenticated" WITH CHECK (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners read their Pro entitlement" ON "public"."pro_entitlements" FOR SELECT TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners read their aquariums" ON "public"."aquariums" FOR SELECT TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners read their inhabitants" ON "public"."inhabitants" FOR SELECT TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners read their maintenance actions" ON "public"."maintenance_actions" FOR SELECT TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners read their measurements" ON "public"."measurements" FOR SELECT TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners read their parameter definitions" ON "public"."parameter_definitions" FOR SELECT TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners read their session events" ON "public"."session_events" FOR SELECT TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners read their sessions" ON "public"."sessions" FOR SELECT TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners read their task occurrences" ON "public"."task_occurrences" FOR SELECT TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners read their tasks" ON "public"."tasks" FOR SELECT TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners update their aquariums" ON "public"."aquariums" FOR UPDATE TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid"))) WITH CHECK (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners update their maintenance actions" ON "public"."maintenance_actions" FOR UPDATE TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid"))) WITH CHECK (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners update their measurements" ON "public"."measurements" FOR UPDATE TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid"))) WITH CHECK (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners update their parameter definitions" ON "public"."parameter_definitions" FOR UPDATE TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid"))) WITH CHECK (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners update their session events" ON "public"."session_events" FOR UPDATE TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid"))) WITH CHECK (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "owners update their sessions" ON "public"."sessions" FOR UPDATE TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid"))) WITH CHECK (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



ALTER TABLE "public"."parameter_definitions" ENABLE ROW LEVEL SECURITY;


CREATE POLICY "participants read the members of their aquariums" ON "public"."aquarium_members" FOR SELECT TO "authenticated" USING ("public"."can_read_aquarium"("aquarium_id"));



CREATE POLICY "participants read their aquariums" ON "public"."aquariums" FOR SELECT TO "authenticated" USING ("public"."can_read_aquarium"("id"));



CREATE POLICY "participants read their inhabitants" ON "public"."inhabitants" FOR SELECT TO "authenticated" USING ("public"."can_read_aquarium"("aquarium_id"));



CREATE POLICY "participants read their maintenance actions" ON "public"."maintenance_actions" FOR SELECT TO "authenticated" USING ("public"."can_read_session"("session_id"));



CREATE POLICY "participants read their measurements" ON "public"."measurements" FOR SELECT TO "authenticated" USING ("public"."can_read_session"("session_id"));



CREATE POLICY "participants read their own notification settings" ON "public"."activity_notification_settings" FOR SELECT TO "authenticated" USING (("account_id" = ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "participants read their parameter definitions" ON "public"."parameter_definitions" FOR SELECT TO "authenticated" USING ("public"."can_read_aquarium"("aquarium_id"));



CREATE POLICY "participants read their session events" ON "public"."session_events" FOR SELECT TO "authenticated" USING ("public"."can_read_session"("session_id"));



CREATE POLICY "participants read their sessions" ON "public"."sessions" FOR SELECT TO "authenticated" USING ("public"."can_read_aquarium"("aquarium_id"));



CREATE POLICY "participants read their task occurrences" ON "public"."task_occurrences" FOR SELECT TO "authenticated" USING ("public"."can_read_aquarium"("aquarium_id"));



CREATE POLICY "participants read their tasks" ON "public"."tasks" FOR SELECT TO "authenticated" USING ("public"."can_read_aquarium"("aquarium_id"));



ALTER TABLE "public"."play_purchase_verifications" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."pro_entitlements" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."product_feedback" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."profiles" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."revenuecat_customers" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."session_events" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."sessions" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."sync_operation_receipts" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."task_occurrences" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."tasks" ENABLE ROW LEVEL SECURITY;




ALTER PUBLICATION "supabase_realtime" OWNER TO "postgres";





GRANT USAGE ON SCHEMA "public" TO "postgres";
GRANT USAGE ON SCHEMA "public" TO "anon";
GRANT USAGE ON SCHEMA "public" TO "authenticated";
GRANT USAGE ON SCHEMA "public" TO "service_role";




























































































































































REVOKE ALL ON FUNCTION "public"."accept_aquarium_invitation"("p_token" "text") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."accept_aquarium_invitation"("p_token" "text") TO "authenticated";



REVOKE ALL ON FUNCTION "public"."activate_claimed_pro_purchase"("p_account_id" "uuid", "p_product_id" "text", "p_purchase_token_hash" "text", "p_valid_until" timestamp with time zone, "p_latest_order_id" "text") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."activate_claimed_pro_purchase"("p_account_id" "uuid", "p_product_id" "text", "p_purchase_token_hash" "text", "p_valid_until" timestamp with time zone, "p_latest_order_id" "text") TO "service_role";



REVOKE ALL ON FUNCTION "public"."add_aquarium_owner_membership"() FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."apply_sync_operation"("p_operation_key" "text", "p_entity_type" "text", "p_entity_id" "uuid", "p_kind" "text", "p_client_updated_at_epoch_millis" bigint, "p_payload" "jsonb") FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."apply_sync_operation"("p_operation_key" "text", "p_entity_type" "text", "p_entity_id" "uuid", "p_kind" "text", "p_client_updated_at_epoch_millis" bigint, "p_base_server_version" bigint, "p_payload" "jsonb") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."apply_sync_operation"("p_operation_key" "text", "p_entity_type" "text", "p_entity_id" "uuid", "p_kind" "text", "p_client_updated_at_epoch_millis" bigint, "p_base_server_version" bigint, "p_payload" "jsonb") TO "authenticated";



REVOKE ALL ON FUNCTION "public"."apply_sync_operation_without_analysis_interval"("p_operation_key" "text", "p_entity_type" "text", "p_entity_id" "uuid", "p_kind" "text", "p_client_updated_at_epoch_millis" bigint, "p_payload" "jsonb") FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."apply_sync_operation_without_aquarium_archive"("p_operation_key" "text", "p_entity_type" "text", "p_entity_id" "uuid", "p_kind" "text", "p_client_updated_at_epoch_millis" bigint, "p_payload" "jsonb") FROM PUBLIC;






REVOKE ALL ON FUNCTION "public"."apply_sync_operation_without_tasks"("p_operation_key" "text", "p_entity_type" "text", "p_entity_id" "uuid", "p_kind" "text", "p_client_updated_at_epoch_millis" bigint, "p_payload" "jsonb") FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."aquarium_invitation_state"("p_token" "text", "p_account_id" "uuid") FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."can_read_aquarium"("p_aquarium_id" "uuid") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."can_read_aquarium"("p_aquarium_id" "uuid") TO "authenticated";



REVOKE ALL ON FUNCTION "public"."can_read_session"("p_session_id" "uuid") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."can_read_session"("p_session_id" "uuid") TO "authenticated";



REVOKE ALL ON FUNCTION "public"."claim_activity_notifications"("p_limit" integer) FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."claim_activity_notifications"("p_limit" integer) TO "service_role";



REVOKE ALL ON FUNCTION "public"."claim_logsnag_delivery"("p_event_hash" "text") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."claim_logsnag_delivery"("p_event_hash" "text") TO "service_role";



REVOKE ALL ON FUNCTION "public"."claim_verified_pro_purchase"("p_account_id" "uuid", "p_product_id" "text", "p_purchase_token_hash" "text", "p_purchase_token_ciphertext" "text", "p_valid_until" timestamp with time zone, "p_latest_order_id" "text") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."claim_verified_pro_purchase"("p_account_id" "uuid", "p_product_id" "text", "p_purchase_token_hash" "text", "p_purchase_token_ciphertext" "text", "p_valid_until" timestamp with time zone, "p_latest_order_id" "text") TO "service_role";



REVOKE ALL ON FUNCTION "public"."complete_logsnag_delivery"("p_event_hash" "text", "p_delivered" boolean) FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."complete_logsnag_delivery"("p_event_hash" "text", "p_delivered" boolean) TO "service_role";



REVOKE ALL ON FUNCTION "public"."create_aquarium_invitation"("p_aquarium_id" "uuid") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."create_aquarium_invitation"("p_aquarium_id" "uuid") TO "authenticated";



REVOKE ALL ON FUNCTION "public"."default_created_by"() FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."delete_abandoned_aquarium"() FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."delete_account_data"("p_operation_key" "text") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."delete_account_data"("p_operation_key" "text") TO "authenticated";



REVOKE ALL ON FUNCTION "public"."delete_owned_account_rows"("p_account_id" "uuid") FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."delete_rows_of_deleted_account"() FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."enforce_aquarium_participant_limit"() FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."forget_push_tokens"("p_tokens" "text"[]) FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."forget_push_tokens"("p_tokens" "text"[]) TO "service_role";



REVOKE ALL ON FUNCTION "public"."inhabitant_activity"() FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."is_aquarium_participant"("p_aquarium_id" "uuid", "p_account_id" "uuid") FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."leave_aquarium"("p_aquarium_id" "uuid") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."leave_aquarium"("p_aquarium_id" "uuid") TO "authenticated";



REVOKE ALL ON FUNCTION "public"."migrate_initial_copy"("p_copy" "jsonb") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."migrate_initial_copy"("p_copy" "jsonb") TO "authenticated";



REVOKE ALL ON FUNCTION "public"."move_aquarium_tenant"("p_aquarium_id" "uuid", "p_from" "uuid", "p_to" "uuid") FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."preview_aquarium_invitation"("p_token" "text") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."preview_aquarium_invitation"("p_token" "text") TO "authenticated";



-- New tables and sequences of public are granted to anon and authenticated by Supabase's default privileges.
-- Take those back first, so the grants below are the only ones, as they were after the migrations.
REVOKE ALL ON ALL TABLES IN SCHEMA "public" FROM "anon", "authenticated";
REVOKE ALL ON ALL SEQUENCES IN SCHEMA "public" FROM "anon", "authenticated";


GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."aquariums" TO "service_role";
GRANT SELECT,INSERT,UPDATE ON TABLE "public"."aquariums" TO "authenticated";



REVOKE ALL ON FUNCTION "public"."pro_covered"("p_aquarium" "public"."aquariums") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."pro_covered"("p_aquarium" "public"."aquariums") TO "authenticated";



REVOKE ALL ON FUNCTION "public"."record_activity"("p_aquarium_id" "uuid", "p_actor_id" "uuid", "p_kind" "text", "p_task_id" "uuid", "p_title" "text", "p_species_id" "text", "p_custom_name" "text", "p_animals" integer) FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."recover_aquarium"("p_aquarium_id" "uuid") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."recover_aquarium"("p_aquarium_id" "uuid") TO "authenticated";



REVOKE ALL ON FUNCTION "public"."recovery_activity"() FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."register_push_token"("p_token" "text") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."register_push_token"("p_token" "text") TO "authenticated";



REVOKE ALL ON FUNCTION "public"."register_revenuecat_customer"("p_account_id" "uuid", "p_app_user_id" "text") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."register_revenuecat_customer"("p_account_id" "uuid", "p_app_user_id" "text") TO "service_role";



REVOKE ALL ON FUNCTION "public"."remove_aquarium_member"("p_aquarium_id" "uuid", "p_account_id" "uuid") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."remove_aquarium_member"("p_aquarium_id" "uuid", "p_account_id" "uuid") TO "authenticated";



REVOKE ALL ON FUNCTION "public"."request_activity_delivery"() FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."requesting_account"() FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."revalidate_claimed_pro_purchase"("p_account_id" "uuid", "p_product_id" "text", "p_purchase_token_hash" "text", "p_active" boolean, "p_valid_until" timestamp with time zone, "p_latest_order_id" "text") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."revalidate_claimed_pro_purchase"("p_account_id" "uuid", "p_product_id" "text", "p_purchase_token_hash" "text", "p_active" boolean, "p_valid_until" timestamp with time zone, "p_latest_order_id" "text") TO "service_role";



REVOKE ALL ON FUNCTION "public"."revoke_aquarium_invitation"("p_aquarium_id" "uuid") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."revoke_aquarium_invitation"("p_aquarium_id" "uuid") TO "authenticated";



REVOKE ALL ON FUNCTION "public"."session_activity"() FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."set_activity_notifications"("p_aquarium_id" "uuid", "p_sessions" boolean, "p_tasks" boolean, "p_inhabitants" boolean, "p_muted_task_ids" "uuid"[]) FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."set_activity_notifications"("p_aquarium_id" "uuid", "p_sessions" boolean, "p_tasks" boolean, "p_inhabitants" boolean, "p_muted_task_ids" "uuid"[]) TO "authenticated";



REVOKE ALL ON FUNCTION "public"."shares_an_aquarium_with"("p_account_id" "uuid") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."shares_an_aquarium_with"("p_account_id" "uuid") TO "authenticated";



REVOKE ALL ON FUNCTION "public"."submit_anonymous_feedback"("feedback_install_id" "uuid", "feedback_message" "text", "feedback_kind" "text", "feedback_species_id" "text", "feedback_app_version" "text", "feedback_language" "text") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."submit_anonymous_feedback"("feedback_install_id" "uuid", "feedback_message" "text", "feedback_kind" "text", "feedback_species_id" "text", "feedback_app_version" "text", "feedback_language" "text") TO "service_role";



REVOKE ALL ON FUNCTION "public"."submit_product_feedback"("feedback_message" "text", "feedback_kind" "text", "feedback_species_id" "text", "feedback_app_version" "text", "feedback_language" "text") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."submit_product_feedback"("feedback_message" "text", "feedback_kind" "text", "feedback_species_id" "text", "feedback_app_version" "text", "feedback_language" "text") TO "authenticated";



REVOKE ALL ON FUNCTION "public"."sync_revenuecat_entitlement"("p_account_id" "uuid", "p_app_user_id" "text", "p_product_id" "text", "p_valid_until" timestamp with time zone, "p_observed_at" timestamp with time zone) FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."sync_revenuecat_entitlement"("p_account_id" "uuid", "p_app_user_id" "text", "p_product_id" "text", "p_valid_until" timestamp with time zone, "p_observed_at" timestamp with time zone) TO "service_role";



REVOKE ALL ON FUNCTION "public"."task_activity"() FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."track_occurrence_resolver"() FROM PUBLIC;



REVOKE ALL ON FUNCTION "public"."unregister_push_token"("p_token" "text") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."unregister_push_token"("p_token" "text") TO "authenticated";


















GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."account_deletion_receipts" TO "service_role";



GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."activity_events" TO "service_role";



GRANT UPDATE ON SEQUENCE "public"."activity_events_id_seq" TO "anon";
GRANT UPDATE ON SEQUENCE "public"."activity_events_id_seq" TO "authenticated";
GRANT UPDATE ON SEQUENCE "public"."activity_events_id_seq" TO "service_role";



GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."activity_notification_settings" TO "service_role";
GRANT SELECT ON TABLE "public"."activity_notification_settings" TO "authenticated";



GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."aquarium_invitations" TO "service_role";



GRANT SELECT,INSERT,REFERENCES,DELETE,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."aquarium_members" TO "service_role";
GRANT SELECT ON TABLE "public"."aquarium_members" TO "authenticated";



GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."device_push_tokens" TO "service_role";



GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."inhabitants" TO "service_role";
GRANT SELECT ON TABLE "public"."inhabitants" TO "authenticated";



GRANT ALL ON TABLE "public"."logsnag_deliveries" TO "service_role";



GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."maintenance_actions" TO "service_role";
GRANT SELECT,INSERT,DELETE,UPDATE ON TABLE "public"."maintenance_actions" TO "authenticated";



GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."measurements" TO "service_role";
GRANT SELECT,INSERT,DELETE,UPDATE ON TABLE "public"."measurements" TO "authenticated";



GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."parameter_definitions" TO "service_role";
GRANT SELECT,INSERT,UPDATE ON TABLE "public"."parameter_definitions" TO "authenticated";



GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."play_purchase_verifications" TO "service_role";



GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."pro_entitlements" TO "service_role";
GRANT SELECT ON TABLE "public"."pro_entitlements" TO "authenticated";



GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."product_feedback" TO "service_role";



GRANT UPDATE ON SEQUENCE "public"."product_feedback_id_seq" TO "anon";
GRANT UPDATE ON SEQUENCE "public"."product_feedback_id_seq" TO "authenticated";
GRANT UPDATE ON SEQUENCE "public"."product_feedback_id_seq" TO "service_role";



GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."profiles" TO "service_role";
GRANT SELECT,INSERT,UPDATE ON TABLE "public"."profiles" TO "authenticated";



GRANT ALL ON TABLE "public"."revenuecat_customers" TO "service_role";



GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."session_events" TO "service_role";
GRANT SELECT,INSERT,DELETE,UPDATE ON TABLE "public"."session_events" TO "authenticated";



GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."sessions" TO "service_role";
GRANT SELECT,INSERT,UPDATE ON TABLE "public"."sessions" TO "authenticated";



GRANT UPDATE ON SEQUENCE "public"."sync_acceptance_order_seq" TO "service_role";



GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."sync_operation_receipts" TO "service_role";



GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."task_occurrences" TO "service_role";
GRANT SELECT ON TABLE "public"."task_occurrences" TO "authenticated";



GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLE "public"."tasks" TO "service_role";
GRANT SELECT ON TABLE "public"."tasks" TO "authenticated";









ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT ALL ON SEQUENCES TO "postgres";
ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT UPDATE ON SEQUENCES TO "anon";
ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT UPDATE ON SEQUENCES TO "authenticated";
ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT UPDATE ON SEQUENCES TO "service_role";






ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT ALL ON FUNCTIONS TO "postgres";






ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT ALL ON TABLES TO "postgres";
ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLES TO "anon";
ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLES TO "authenticated";
ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT REFERENCES,TRIGGER,TRUNCATE,MAINTAIN ON TABLES TO "service_role";


-- Deleting an account by any path (the app's delete-account function or the dashboard) goes through
-- delete_owned_account_rows: an Aquarium with other participants awaits recovery instead of vanishing.
CREATE OR REPLACE TRIGGER "delete_owned_rows" BEFORE DELETE ON "auth"."users" FOR EACH ROW EXECUTE FUNCTION "public"."delete_rows_of_deleted_account"();
