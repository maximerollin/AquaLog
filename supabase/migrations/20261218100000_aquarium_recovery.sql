-- Recovering a shared Aquarium (#103). When its owner deletes their account, a shared Aquarium is kept for its
-- Members instead of being erased: it waits, with no owner, until one Member recovers it and becomes its owner.
-- Members who decline leave it; the last one to leave deletes it. An Aquarium nobody else participates in is
-- still deleted with its owner's account, as before.
--
-- While it waits, the Aquarium and every row in it move to a fresh tenant: a random account_id that is no
-- account at all. The deleted owner's identifier is then nowhere in the Aquarium, nobody passes the owner
-- checks (inviting, removing, archiving), and pro_covered finds no Pro: everyone sees the Aquarium in Free.
-- Recovering moves the rows again, to the Member who recovers it.
--
-- For that, the rows of an Aquarium stop referencing auth.users: deleting an account now goes through
-- delete_owned_account_rows, from delete_account_data and from a trigger on auth.users (which also covers an
-- account deleted from the dashboard). Their composite foreign keys become deferrable so all the rows of one
-- Aquarium can change tenant in one transaction.

alter table public.aquariums add column awaiting_recovery_since timestamptz;

do $$
declare
    v_tables regclass[] := array[
        'public.aquariums', 'public.parameter_definitions', 'public.sessions', 'public.measurements',
        'public.maintenance_actions', 'public.session_events', 'public.inhabitants', 'public.tasks',
        'public.task_occurrences'
    ]::regclass[];
    v_constraint record;
begin
    for v_constraint in
        select c.conrelid::regclass as table_name, c.conname
        from pg_catalog.pg_constraint c
        join pg_catalog.pg_attribute a on a.attrelid = c.conrelid and a.attnum = c.conkey[1]
        where c.contype = 'f'
          and c.confrelid = 'auth.users'::regclass
          and c.conrelid = any (v_tables || 'public.sync_operation_receipts'::regclass)
          and array_length(c.conkey, 1) = 1
          and a.attname = 'account_id'
    loop
        execute format('alter table %s drop constraint %I', v_constraint.table_name, v_constraint.conname);
    end loop;

    for v_constraint in
        select c.conrelid::regclass as table_name, c.conname
        from pg_catalog.pg_constraint c
        where c.contype = 'f' and c.conrelid = any (v_tables) and c.confrelid = any (v_tables)
    loop
        execute format(
            'alter table %s alter constraint %I deferrable initially immediate',
            v_constraint.table_name, v_constraint.conname
        );
    end loop;
end;
$$;

-- apply_sync_operation runs a Member's write as the tenant, then sets created_by to the Member. A waiting
-- Aquarium's tenant is no account, so the provisional author is left empty instead of the tenant.
create or replace function public.default_created_by()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
    new.created_by := coalesce(new.created_by, (select u.id from auth.users u where u.id = auth.uid()));
    return new;
end;
$$;

revoke all on function public.default_created_by() from public, anon, authenticated;

-- Moves one Aquarium and everything in it from one tenant to another. Only its rows move: the account's
-- other Aquariums stay. Checked as a whole once every table has moved.
create function public.move_aquarium_tenant(p_aquarium_id uuid, p_from uuid, p_to uuid)
returns void
language plpgsql
security definer
set search_path = ''
as $$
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

-- Everything an account owns, removed before the account itself: its shared Aquariums start waiting for
-- recovery, the others are deleted. Its memberships, profile and invitations go with auth.users, and
-- created_by is cleared there (« Ancien participant »). Can be replayed.
create function public.delete_owned_account_rows(p_account_id uuid)
returns void
language plpgsql
security definer
set search_path = ''
as $$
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

-- Same function as in 20261124100000_tasks.sql, the rows now removed by delete_owned_account_rows.
create or replace function public.delete_account_data(p_operation_key text)
returns void
language plpgsql
security definer
set search_path = ''
as $$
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

-- An account deleted any other way (the dashboard, the Auth admin API) is handled the same.
create function public.delete_rows_of_deleted_account()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
    perform public.delete_owned_account_rows(old.id);
    return old;
end;
$$;

create trigger delete_owned_rows
before delete on auth.users
for each row execute function public.delete_rows_of_deleted_account();

-- The last participant of a waiting Aquarium is gone (declined, deleted their account): nobody can recover
-- it any more, so it is deleted with everything in it.
create function public.delete_abandoned_aquarium()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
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

create trigger aquarium_members_abandoned
after delete on public.aquarium_members
for each row execute function public.delete_abandoned_aquarium();

-- The first Member to recover a waiting Aquarium becomes its owner; the others stay Members. The Aquarium
-- row is locked, so of two Members recovering at once the second gets « taken ». Can be replayed.
create function public.recover_aquarium(p_aquarium_id uuid)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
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

revoke all on function public.move_aquarium_tenant(uuid, uuid, uuid) from public, anon, authenticated;
revoke all on function public.delete_owned_account_rows(uuid) from public, anon, authenticated;
revoke all on function public.delete_rows_of_deleted_account() from public, anon, authenticated;
revoke all on function public.delete_abandoned_aquarium() from public, anon, authenticated;
revoke all on function public.recover_aquarium(uuid) from public, anon;
grant execute on function public.recover_aquarium(uuid) to authenticated;
