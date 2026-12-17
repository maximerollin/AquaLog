-- Invitations to share an Aquarium (#100). The owner shows a QR code holding a link whose token is created
-- here; whoever signs in with it can become a Member until it expires or is revoked.
-- Every refusal a person can meet is a `status` in the answer, not an error: the app shows a message for each.

create extension if not exists pgcrypto with schema extensions;

-- One link at a time per Aquarium: creating another replaces it, revoking deletes it. Only the token's hash is
-- stored, so reading this table does not let anyone join.
create table public.aquarium_invitations (
    aquarium_id uuid primary key references public.aquariums(id) on delete cascade,
    token_hash bytea not null unique,
    created_at timestamptz not null default clock_timestamp(),
    expires_at timestamptz not null
);

alter table public.aquarium_invitations enable row level security;
revoke all on public.aquarium_invitations from public, anon, authenticated;

-- What p_account_id can do with a token. 'full' comes before 'aquarium_limit': Pro must not be offered for an
-- Aquarium nobody can join any more. The Free limit is the app's FREE_AQUARIUM_LIMIT, checked here too because
-- the app only knows it from its local copy.
create function public.aquarium_invitation_state(p_token text, p_account_id uuid)
returns jsonb
language plpgsql
stable
security definer
set search_path = ''
as $$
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

-- The token is returned once and cannot be read again. 'unavailable' covers an Aquarium that is not the
-- caller's, is archived, or has not reached the server yet.
create function public.create_aquarium_invitation(p_aquarium_id uuid)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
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

create function public.revoke_aquarium_invitation(p_aquarium_id uuid)
returns void
language plpgsql
security definer
set search_path = ''
as $$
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

-- What the invited account is shown before it confirms. Changes nothing.
create function public.preview_aquarium_invitation(p_token text)
returns jsonb
language plpgsql
stable
security definer
set search_path = ''
as $$
begin
    if auth.uid() is null then
        raise exception using errcode = '28000', message = 'authentication required';
    end if;
    return public.aquarium_invitation_state(p_token, auth.uid());
end;
$$;

-- Same answer as the preview, with 'joined' once the caller is a Member. Accepting again after a lost answer
-- gives 'already_member' and the Aquarium, which the app treats as a success.
create function public.accept_aquarium_invitation(p_token text)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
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

-- Leaving and removing keep what the Member recorded in the Aquarium's history. Both can be replayed.
create function public.leave_aquarium(p_aquarium_id uuid)
returns void
language plpgsql
security definer
set search_path = ''
as $$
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

create function public.remove_aquarium_member(p_aquarium_id uuid, p_account_id uuid)
returns void
language plpgsql
security definer
set search_path = ''
as $$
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

revoke all on function public.aquarium_invitation_state(text, uuid) from public, anon, authenticated;
revoke all on function public.create_aquarium_invitation(uuid) from public, anon;
revoke all on function public.revoke_aquarium_invitation(uuid) from public, anon;
revoke all on function public.preview_aquarium_invitation(text) from public, anon;
revoke all on function public.accept_aquarium_invitation(text) from public, anon;
revoke all on function public.leave_aquarium(uuid) from public, anon;
revoke all on function public.remove_aquarium_member(uuid, uuid) from public, anon;
grant execute on function public.create_aquarium_invitation(uuid) to authenticated;
grant execute on function public.revoke_aquarium_invitation(uuid) to authenticated;
grant execute on function public.preview_aquarium_invitation(text) to authenticated;
grant execute on function public.accept_aquarium_invitation(text) to authenticated;
grant execute on function public.leave_aquarium(uuid) to authenticated;
grant execute on function public.remove_aquarium_member(uuid, uuid) to authenticated;
