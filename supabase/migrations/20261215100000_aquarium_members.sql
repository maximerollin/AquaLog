-- Shared Aquariums (#99): an Aquarium has one owner and up to five Members. Rows keep the owner's account_id,
-- which stays the tenant key that the composite foreign keys (account_id, aquarium_id) require; who may read
-- them now comes from aquarium_members, and created_by records which participant wrote each row.
-- Inviting, leaving and recovering an Aquarium come later (#100, #103): here a Member can only be added by
-- the service role.

create table public.aquarium_members (
    aquarium_id uuid not null references public.aquariums(id) on delete cascade,
    account_id uuid not null references auth.users(id) on delete cascade,
    role text not null check (role in ('owner', 'member')),
    joined_at timestamptz not null default clock_timestamp(),
    primary key (aquarium_id, account_id)
);

create unique index aquarium_members_one_owner on public.aquarium_members (aquarium_id) where role = 'owner';
create index aquarium_members_by_account on public.aquarium_members (account_id);

-- Six participants at most, the owner included. The Aquarium row is locked so two concurrent joins cannot
-- both see five.
create function public.enforce_aquarium_participant_limit()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
    perform 1 from public.aquariums where id = new.aquarium_id for update;
    if (select count(*) from public.aquarium_members where aquarium_id = new.aquarium_id) >= 6 then
        raise exception using errcode = '23514', message = 'an Aquarium has at most six participants';
    end if;
    return new;
end;
$$;

create trigger aquarium_members_participant_limit
before insert on public.aquarium_members
for each row execute function public.enforce_aquarium_participant_limit();

-- Every Aquarium, however it is written (sync, initial account copy), has its owner as a participant.
create function public.add_aquarium_owner_membership()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
    insert into public.aquarium_members (aquarium_id, account_id, role)
    values (new.id, new.account_id, 'owner')
    on conflict do nothing;
    return new;
end;
$$;

create trigger aquariums_owner_membership
after insert on public.aquariums
for each row execute function public.add_aquarium_owner_membership();

insert into public.aquarium_members (aquarium_id, account_id, role)
select id, account_id, 'owner' from public.aquariums
on conflict do nothing;

revoke all on function public.enforce_aquarium_participant_limit() from public, anon, authenticated;
revoke all on function public.add_aquarium_owner_membership() from public, anon, authenticated;

-- Membership checks. They bypass RLS (security definer), so the policies below never recurse into
-- aquarium_members' own policy.
create function public.is_aquarium_participant(p_aquarium_id uuid, p_account_id uuid)
returns boolean
language sql
stable
security definer
set search_path = ''
as $$
    select exists (
        select 1 from public.aquarium_members
        where aquarium_id = p_aquarium_id and account_id = p_account_id
    );
$$;

create function public.can_read_aquarium(p_aquarium_id uuid)
returns boolean
language sql
stable
security definer
set search_path = ''
as $$
    select public.is_aquarium_participant(p_aquarium_id, (select auth.uid()));
$$;

create function public.can_read_session(p_session_id uuid)
returns boolean
language sql
stable
security definer
set search_path = ''
as $$
    select exists (
        select 1 from public.sessions s
        join public.aquarium_members m on m.aquarium_id = s.aquarium_id
        where s.id = p_session_id and m.account_id = (select auth.uid())
    );
$$;

create function public.shares_an_aquarium_with(p_account_id uuid)
returns boolean
language sql
stable
security definer
set search_path = ''
as $$
    select exists (
        select 1 from public.aquarium_members mine
        join public.aquarium_members theirs on theirs.aquarium_id = mine.aquarium_id
        where mine.account_id = (select auth.uid()) and theirs.account_id = p_account_id
    );
$$;

revoke all on function public.is_aquarium_participant(uuid, uuid) from public, anon, authenticated;
revoke all on function public.can_read_aquarium(uuid) from public, anon;
revoke all on function public.can_read_session(uuid) from public, anon;
revoke all on function public.shares_an_aquarium_with(uuid) from public, anon;
grant execute on function public.can_read_aquarium(uuid) to authenticated;
grant execute on function public.can_read_session(uuid) to authenticated;
grant execute on function public.shares_an_aquarium_with(uuid) to authenticated;

alter table public.aquarium_members enable row level security;
revoke all on public.aquarium_members from anon, authenticated;
grant select on public.aquarium_members to authenticated;
-- Joining is the service role's until the invitation flow (#100) exists.
grant select, insert, delete on public.aquarium_members to service_role;

create policy "participants read the members of their aquariums"
on public.aquarium_members for select to authenticated
using (public.can_read_aquarium(aquarium_id));

-- Participants read every row of their Aquariums. The owner policies stay: they are a subset, and
-- direct writes remain owner-only; a Member writes only through apply_sync_operation.
create policy "participants read their aquariums"
on public.aquariums for select to authenticated
using (public.can_read_aquarium(id));
create policy "participants read their parameter definitions"
on public.parameter_definitions for select to authenticated
using (public.can_read_aquarium(aquarium_id));
create policy "participants read their sessions"
on public.sessions for select to authenticated
using (public.can_read_aquarium(aquarium_id));
create policy "participants read their measurements"
on public.measurements for select to authenticated
using (public.can_read_session(session_id));
create policy "participants read their maintenance actions"
on public.maintenance_actions for select to authenticated
using (public.can_read_session(session_id));
create policy "participants read their session events"
on public.session_events for select to authenticated
using (public.can_read_session(session_id));
create policy "participants read their inhabitants"
on public.inhabitants for select to authenticated
using (public.can_read_aquarium(aquarium_id));
create policy "participants read their tasks"
on public.tasks for select to authenticated
using (public.can_read_aquarium(aquarium_id));
create policy "participants read their task occurrences"
on public.task_occurrences for select to authenticated
using (public.can_read_aquarium(aquarium_id));

-- Display name shown to the other participants (asked when sharing or joining, #100).
create table public.profiles (
    account_id uuid primary key references auth.users(id) on delete cascade,
    display_name text not null check (char_length(btrim(display_name)) between 1 and 40),
    updated_at timestamptz not null default clock_timestamp()
);

alter table public.profiles enable row level security;
revoke all on public.profiles from anon, authenticated;
grant select, insert, update on public.profiles to authenticated;

create policy "accounts read their profile and their fellow participants'"
on public.profiles for select to authenticated
using (account_id = (select auth.uid()) or public.shares_an_aquarium_with(account_id));
create policy "accounts create their profile"
on public.profiles for insert to authenticated
with check (account_id = (select auth.uid()));
create policy "accounts update their profile"
on public.profiles for update to authenticated
using (account_id = (select auth.uid()))
with check (account_id = (select auth.uid()));

-- The participant who created each row. Existing rows were all written by their owner. A participant who
-- deletes their account leaves their rows in the Aquarium's history with no author (« Ancien participant »).
do $$
declare
    v_table text;
begin
    foreach v_table in array array[
        'sessions', 'measurements', 'maintenance_actions', 'session_events', 'tasks', 'task_occurrences'
    ] loop
        execute format(
            'alter table public.%I add column created_by uuid references auth.users(id) on delete set null',
            v_table
        );
        execute format('update public.%I set created_by = account_id', v_table);
    end loop;
end;
$$;

-- Rows inserted outside apply_sync_operation (initial account copy) are created by the signed-in account.
create function public.default_created_by()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
    new.created_by := coalesce(new.created_by, auth.uid());
    return new;
end;
$$;

do $$
declare
    v_table text;
begin
    foreach v_table in array array[
        'sessions', 'measurements', 'maintenance_actions', 'session_events', 'tasks', 'task_occurrences'
    ] loop
        execute format(
            'create trigger %I before insert on public.%I for each row execute function public.default_created_by()',
            v_table || '_default_created_by',
            v_table
        );
    end loop;
end;
$$;

revoke all on function public.default_created_by() from public, anon, authenticated;

-- Pro of the owner covers the whole Aquarium. Read by the client as a computed field
-- (aquariums?select=*,pro_covered): a Member cannot read the owner's pro_entitlements row. Only the stored
-- row of an Aquarium the caller participates in is considered, whatever row value is passed in.
create function public.pro_covered(p_aquarium public.aquariums)
returns boolean
language sql
stable
security definer
set search_path = ''
as $$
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

revoke all on function public.pro_covered(public.aquariums) from public, anon;
grant execute on function public.pro_covered(public.aquariums) to authenticated;

-- The client entry point, now open to every participant. Rows stay under the owner's account_id (the
-- tenant), so the operation is resolved to its tenant first:
--   * an existing row keeps its tenant;
--   * a new row joins the tenant of the Aquarium (or Session) its payload names;
--   * a new Aquarium belongs to the caller.
-- A caller who is not the tenant must participate in every Aquarium the row is in or moves to. The
-- six-argument chain (validation, entity mapping, archive, analysis-interval, photo and task wrappers) then
-- runs as the tenant: auth.uid() is pointed at the tenant for that call only and restored right after, so
-- that chain is reused unchanged. Receipts and versions are kept under the tenant too, which makes a
-- replayed operation idempotent whoever sends it.
create or replace function public.apply_sync_operation(
    p_operation_key text,
    p_entity_type text,
    p_entity_id uuid,
    p_kind text,
    p_client_updated_at_epoch_millis bigint,
    p_base_server_version bigint,
    p_payload jsonb
)
returns void
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_caller uuid := auth.uid();
    v_tenant uuid;
    v_table text;
    v_existing_account uuid;
    v_existing_aquarium uuid;
    v_target_aquarium uuid;
    v_previous_claim_sub text;
    v_kept_is_archived boolean;
    v_kept_photo_id uuid;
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

    -- Archiving and the cover photo stay the owner's: a Member's upsert of the Aquarium keeps them.
    if p_entity_type = 'aquarium' and v_tenant <> v_caller then
        select is_archived, photo_id into v_kept_is_archived, v_kept_photo_id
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
            set is_archived = v_kept_is_archived, photo_id = v_kept_photo_id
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
$$;

revoke all on function public.apply_sync_operation(text, text, uuid, text, bigint, bigint, jsonb)
from public, anon;
grant execute on function public.apply_sync_operation(text, text, uuid, text, bigint, bigint, jsonb)
to authenticated;
