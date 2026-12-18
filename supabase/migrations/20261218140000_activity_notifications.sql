-- Push notifications of the other participants' activity (#102). When someone records a Session, completes a
-- Tâche or adds or removes inhabitants in a shared Aquarium, the others are told on their phones; never the
-- person who did it. When an owner deletes their account, the Members are told the Aquarium waits for one of
-- them to recover it (#103).
--
-- Triggers record each activity in activity_events, in the transaction that writes it. The
-- send-activity-notifications Edge Function claims them (claiming deletes them: nothing is kept once sent),
-- applies each participant's settings and sends a data message per phone through Firebase Cloud Messaging.
-- The phone writes the notification in its own language. After each recorded activity, pg_net asks the
-- function to deliver, once Vault holds its URL and secret (docs/deployment.md); without them, events wait.
--
-- Only what the notification shows leaves the database: the Aquarium's name, the participant's display name,
-- the Tâche's title or the inhabitants' species and number.

create extension if not exists pg_net with schema extensions;

-- One row per phone of an account, registered by the app once signed in and removed when it signs out.
create table public.device_push_tokens (
    token text primary key check (char_length(token) between 1 and 4096),
    account_id uuid not null references auth.users(id) on delete cascade,
    updated_at timestamptz not null default clock_timestamp()
);

create index device_push_tokens_by_account on public.device_push_tokens (account_id);

alter table public.device_push_tokens enable row level security;
revoke all on public.device_push_tokens from anon, authenticated;

-- What each participant wants to hear about in one Aquarium. No row: everything. Gone with their membership.
create table public.activity_notification_settings (
    aquarium_id uuid not null,
    account_id uuid not null,
    sessions boolean not null default true,
    tasks boolean not null default true,
    inhabitants boolean not null default true,
    -- Tâches have no category: each one muted on its own, even while tasks stays on.
    muted_task_ids uuid[] not null default '{}' check (cardinality(muted_task_ids) <= 500),
    updated_at timestamptz not null default clock_timestamp(),
    primary key (aquarium_id, account_id),
    foreign key (aquarium_id, account_id) references public.aquarium_members(aquarium_id, account_id) on delete cascade
);

create index activity_notification_settings_by_account on public.activity_notification_settings (account_id);

alter table public.activity_notification_settings enable row level security;
revoke all on public.activity_notification_settings from anon, authenticated;
grant select on public.activity_notification_settings to authenticated;

create policy "participants read their own notification settings"
on public.activity_notification_settings for select to authenticated
using (account_id = (select auth.uid()));

-- Activity waiting to be sent. Never readable by clients.
create table public.activity_events (
    id bigint generated always as identity primary key,
    aquarium_id uuid not null references public.aquariums(id) on delete cascade,
    actor_id uuid references auth.users(id) on delete cascade,
    kind text not null check (kind in ('session', 'task', 'inhabitants_added', 'inhabitants_removed', 'recovery')),
    task_id uuid,
    title text,
    species_id text,
    custom_name text,
    animals integer,
    created_at timestamptz not null default clock_timestamp()
);

alter table public.activity_events enable row level security;
revoke all on public.activity_events from anon, authenticated;

-- The account that sent the request. apply_sync_operation runs a Member's write as the tenant by replacing
-- request.jwt.claim.sub only; request.jwt.claims keeps the participant who sent it.
create function public.requesting_account()
returns uuid
language sql
stable
security definer
set search_path = ''
as $$
    select u.id from auth.users u
    where u.id = coalesce(
        nullif(pg_catalog.current_setting('request.jwt.claims', true), '')::jsonb ->> 'sub',
        nullif(pg_catalog.current_setting('request.jwt.claim.sub', true), '')
    )::uuid;
$$;

revoke all on function public.requesting_account() from public, anon, authenticated;

-- Activity older than a week is history arriving late (a phone offline for long): nobody is told.
create function public.is_recent(p_epoch_millis bigint)
returns boolean
language sql
stable
set search_path = ''
as $$
    select p_epoch_millis > (extract(epoch from pg_catalog.clock_timestamp()) * 1000)::bigint - 7 * 86400000;
$$;

-- Recorded only in a shared Aquarium, for an actor who is an account.
create function public.record_activity(
    p_aquarium_id uuid,
    p_actor_id uuid,
    p_kind text,
    p_task_id uuid default null,
    p_title text default null,
    p_species_id text default null,
    p_custom_name text default null,
    p_animals integer default null
)
returns void
language plpgsql
security definer
set search_path = ''
as $$
begin
    if p_actor_id is null
        or (select count(*) from public.aquarium_members where aquarium_id = p_aquarium_id) < 2 then
        return;
    end if;
    insert into public.activity_events (aquarium_id, actor_id, kind, task_id, title, species_id, custom_name, animals)
    values (p_aquarium_id, p_actor_id, p_kind, p_task_id, p_title, p_species_id, p_custom_name, p_animals);
end;
$$;

revoke all on function public.record_activity(uuid, uuid, text, uuid, text, text, text, integer)
from public, anon, authenticated;

-- One notification per Session, not per Measurement: only the Session row counts, when it is first stored.
create function public.session_activity()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
    if new.deleted_at_epoch_millis is null and public.is_recent(new.occurred_at_epoch_millis) then
        perform public.record_activity(new.aquarium_id, public.requesting_account(), 'session');
    end if;
    return null;
end;
$$;

create trigger sessions_activity
after insert on public.sessions
for each row execute function public.session_activity();

-- Only a Tâche completed is told; postponing or skipping it is not. resolved_by is set before this runs.
create function public.task_activity()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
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

create trigger task_occurrences_activity
after insert or update on public.task_occurrences
for each row execute function public.task_activity();

-- Inhabitants added: a row inserted present. Removed: a row that leaves, or the part split off a group as it
-- leaves (inserted already removed). A group's count going down is the other half of that split.
create function public.inhabitant_activity()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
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

create trigger inhabitants_activity
after insert or update on public.inhabitants
for each row execute function public.inhabitant_activity();

-- The owner deleted their account: every remaining participant is told, whatever their settings.
create function public.recovery_activity()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
    if old.awaiting_recovery_since is null and new.awaiting_recovery_since is not null then
        insert into public.activity_events (aquarium_id, kind) values (new.id, 'recovery');
    end if;
    return null;
end;
$$;

create trigger aquariums_recovery_activity
after update of awaiting_recovery_since on public.aquariums
for each row execute function public.recovery_activity();

-- Asks the Edge Function to deliver, after the transaction commits (pg_net sends in the background).
create function public.request_activity_delivery()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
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

create trigger activity_events_request_delivery
after insert on public.activity_events
for each statement execute function public.request_activity_delivery();

revoke all on function public.session_activity() from public, anon, authenticated;
revoke all on function public.task_activity() from public, anon, authenticated;
revoke all on function public.inhabitant_activity() from public, anon, authenticated;
revoke all on function public.recovery_activity() from public, anon, authenticated;
revoke all on function public.request_activity_delivery() from public, anon, authenticated;

-- The app registers its phone once signed in, and again when Firebase renews the token. A token that moves to
-- another account (someone else signs in on the phone) leaves the previous one. Ten phones at most per account.
create function public.register_push_token(p_token text)
returns void
language plpgsql
security definer
set search_path = ''
as $$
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

create function public.unregister_push_token(p_token text)
returns void
language sql
security definer
set search_path = ''
as $$
    delete from public.device_push_tokens where token = p_token and account_id = auth.uid();
$$;

create function public.set_activity_notifications(
    p_aquarium_id uuid,
    p_sessions boolean,
    p_tasks boolean,
    p_inhabitants boolean,
    p_muted_task_ids uuid[]
)
returns void
language plpgsql
security definer
set search_path = ''
as $$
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

revoke all on function public.register_push_token(text) from public, anon;
revoke all on function public.unregister_push_token(text) from public, anon;
revoke all on function public.set_activity_notifications(uuid, boolean, boolean, boolean, uuid[]) from public, anon;
grant execute on function public.register_push_token(text) to authenticated;
grant execute on function public.unregister_push_token(text) to authenticated;
grant execute on function public.set_activity_notifications(uuid, boolean, boolean, boolean, uuid[]) to authenticated;

-- What to send, one row per phone and group of activity: a participant's Sessions in one Aquarium make one
-- notification. Claimed events are deleted; those older than an hour (delivery was down) are dropped unsent.
-- Details are given for a single activity only (« Léa a fait Changement d'eau »), else a count.
create function public.claim_activity_notifications(p_limit integer default 500)
returns table (
    token text,
    kind text,
    aquarium_id uuid,
    aquarium_name text,
    actor_name text,
    activities integer,
    task_title text,
    species_id text,
    custom_name text,
    animals integer
)
language sql
security definer
set search_path = ''
as $$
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

-- Tokens Firebase no longer knows: the app was uninstalled or its data cleared.
create function public.forget_push_tokens(p_tokens text[])
returns void
language sql
security definer
set search_path = ''
as $$
    delete from public.device_push_tokens where token = any (p_tokens);
$$;

revoke all on function public.claim_activity_notifications(integer) from public, anon, authenticated;
revoke all on function public.forget_push_tokens(text[]) from public, anon, authenticated;
grant execute on function public.claim_activity_notifications(integer) to service_role;
grant execute on function public.forget_push_tokens(text[]) to service_role;
