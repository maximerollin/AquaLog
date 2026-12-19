begin;

create extension if not exists pgtap with schema extensions;
select plan(27);

-- O owns « Salon », shared with M and N, and « Bureau », private. S participates in nothing.
insert into auth.users (id, aud, role, email, encrypted_password, created_at, updated_at)
select ('17000000-0000-0000-0000-00000000000' || n)::uuid, 'authenticated', 'authenticated',
       'activity-' || n || '@example.com', '', now(), now()
from generate_series(1, 4) as n;

create function pg_temp.act_as(p_number int) returns void language sql as $$
    select set_config('request.jwt.claims',
        json_build_object('sub', '17000000-0000-0000-0000-00000000000' || p_number, 'role', 'authenticated')::text, true);
$$;

create function pg_temp.now_millis(p_days_ago int default 0) returns bigint language sql as $$
    select (extract(epoch from now()) * 1000)::bigint - p_days_ago * 86400000::bigint;
$$;

create function pg_temp.session(p_key text, p_aquarium int, p_days_ago int default 0) returns void language plpgsql as $$
declare
    v_id uuid := gen_random_uuid();
begin
    perform public.apply_sync_operation(
        p_key, 'session', v_id, 'upsert', 1, 0,
        json_build_object('id', v_id, 'aquarium_id', '27000000-0000-0000-0000-00000000000' || p_aquarium,
            'occurred_at_epoch_millis', pg_temp.now_millis(p_days_ago), 'created_at_epoch_millis', pg_temp.now_millis())::jsonb
    );
end;
$$;

-- Task p_task (1 or 2) has one Occurrence per p_day; p_resolution may be null.
create function pg_temp.occurrence(p_key text, p_task int, p_day int, p_resolution text) returns void language sql as $$
    select public.apply_sync_operation(
        p_key, 'task_occurrence', ('97000000-0000-0000-0000-000000000' || p_task || p_day)::uuid, 'upsert', 1, 0,
        json_build_object('id', '97000000-0000-0000-0000-000000000' || p_task || p_day,
            'task_id', '96000000-0000-0000-0000-00000000000' || p_task,
            'aquarium_id', '27000000-0000-0000-0000-000000000001',
            'title', case p_task when 1 then 'Water change' else 'Feed the fish' end,
            'due_year', 2027, 'due_month', 1, 'due_day', p_day, 'minute_of_day', null, 'time_zone_id', 'Europe/Paris',
            'resolution', p_resolution,
            'resolved_at_epoch_millis', case when p_resolution is null then null else pg_temp.now_millis() end,
            'maintenance_action_type', null)::jsonb
    );
$$;

create function pg_temp.inhabitants(p_key text, p_id text, p_count int, p_removed boolean) returns void language sql as $$
    select public.apply_sync_operation(
        p_key, 'inhabitant', p_id::uuid, 'upsert', 1, 0,
        json_build_object('id', p_id, 'aquarium_id', '27000000-0000-0000-0000-000000000001', 'species_id', 'neon-tetra',
            'custom_name', null, 'family', 'TETRA', 'count', p_count,
            'added_at_epoch_millis', pg_temp.now_millis(),
            'removed_at_epoch_millis', case when p_removed then pg_temp.now_millis() end)::jsonb
    );
$$;

-- What is sent, as « token:kind:actor:activities » lines in a stable order.
create temporary table sent (line text);
grant all on sent to authenticated;
create function pg_temp.deliver() returns text[] language plpgsql as $$
begin
    delete from sent;
    insert into sent
    select c.token || ':' || c.kind || ':' || coalesce(c.actor_name, '-') || ':' || c.activities
    from public.claim_activity_notifications() c;
    return (select coalesce(array_agg(line order by line), '{}') from sent);
end;
$$;

set local role authenticated;
select pg_temp.act_as(1);
select public.apply_sync_operation(
    'o-salon', 'aquarium', '27000000-0000-0000-0000-000000000001', 'upsert', 1, 0,
    '{"id":"27000000-0000-0000-0000-000000000001","name":"Salon","volume":60,"volume_unit":"liters","created_at_epoch_millis":1,"profile":"established","is_archived":false}'::jsonb
);
select public.apply_sync_operation(
    'o-bureau', 'aquarium', '27000000-0000-0000-0000-000000000002', 'upsert', 1, 0,
    '{"id":"27000000-0000-0000-0000-000000000002","name":"Bureau","volume":60,"volume_unit":"liters","created_at_epoch_millis":1,"profile":"established","is_archived":false}'::jsonb
);
select public.apply_sync_operation(
    'o-task-1', 'task', '96000000-0000-0000-0000-000000000001', 'upsert', 1, 0,
    '{"id":"96000000-0000-0000-0000-000000000001","aquarium_id":"27000000-0000-0000-0000-000000000001","title":"Water change","recurrence":"weekly","monthly_anchor_day":10,"maintenance_action_type":null}'::jsonb
);
select public.apply_sync_operation(
    'o-task-2', 'task', '96000000-0000-0000-0000-000000000002', 'upsert', 1, 0,
    '{"id":"96000000-0000-0000-0000-000000000002","aquarium_id":"27000000-0000-0000-0000-000000000001","title":"Feed the fish","recurrence":"daily","monthly_anchor_day":10,"maintenance_action_type":null}'::jsonb
);
select pg_temp.session('o-alone', 1);
select public.register_push_token('o-phone');

reset role;
insert into public.aquarium_members (aquarium_id, account_id, role) values
  ('27000000-0000-0000-0000-000000000001', '17000000-0000-0000-0000-000000000002', 'member'),
  ('27000000-0000-0000-0000-000000000001', '17000000-0000-0000-0000-000000000003', 'member');
insert into public.profiles (account_id, display_name) values
  ('17000000-0000-0000-0000-000000000001', 'Max'), ('17000000-0000-0000-0000-000000000002', 'Léa');

select is(pg_temp.deliver(), '{}'::text[], 'nothing is told about an Aquarium before it is shared');

set local role authenticated;
select pg_temp.act_as(2);
select public.register_push_token('m-phone');
select public.register_push_token('m-tablet');
select pg_temp.act_as(3);
select public.register_push_token('n-phone');

-- Sessions.
select pg_temp.act_as(2);
select pg_temp.session('m-session', 1);
reset role;
select is(
  pg_temp.deliver(), array['n-phone:session:Léa:1', 'o-phone:session:Léa:1'],
  'a Session tells every other participant''s phone, never its author''s'
);
select is((select count(*) from public.activity_events), 0::bigint, 'claimed activity is not kept');

set local role authenticated;
select pg_temp.act_as(1);
select pg_temp.session('o-bureau-session', 2);
select pg_temp.session('o-old-session', 1, 10);
reset role;
select is(pg_temp.deliver(), '{}'::text[], 'a private Aquarium and a Session from last week tell nobody');

set local role authenticated;
select pg_temp.act_as(2);
select pg_temp.session('m-first', 1);
select pg_temp.session('m-second', 1);
reset role;
select is(
  pg_temp.deliver(), array['n-phone:session:Léa:2', 'o-phone:session:Léa:2'],
  'several Sessions at once make one notification per phone'
);

-- Tâches.
set local role authenticated;
select pg_temp.act_as(1);
select pg_temp.occurrence('o-due', 1, 10, null);
reset role;
select is(pg_temp.deliver(), '{}'::text[], 'a new pending Occurrence tells nobody');
set local role authenticated;
select pg_temp.act_as(2);
select pg_temp.occurrence('m-done', 1, 10, 'completed');
reset role;
select is(
  (select array_agg(token || ':' || task_title || ':' || actor_name order by token) from public.claim_activity_notifications()),
  array['n-phone:Water change:Léa', 'o-phone:Water change:Léa'],
  'a Tâche done tells the others its title and who did it'
);
set local role authenticated;
select pg_temp.occurrence('m-done-again', 1, 10, 'completed');
select pg_temp.occurrence('m-postponed', 1, 11, 'postponed');
select pg_temp.occurrence('m-skipped', 1, 12, 'ignored');
reset role;
select is(pg_temp.deliver(), '{}'::text[], 'saving it again, postponing or skipping a Tâche tells nobody');

-- Inhabitants: six added, then two of them leave (the group shrinks, the two are split off already removed).
set local role authenticated;
select pg_temp.act_as(2);
select pg_temp.inhabitants('m-add', '98000000-0000-0000-0000-000000000001', 6, false);
reset role;
select is(
  (select array_agg(kind || ':' || species_id || ':' || animals order by token) from public.claim_activity_notifications()),
  array['inhabitants_added:neon-tetra:6', 'inhabitants_added:neon-tetra:6'],
  'inhabitants added tell their species and number'
);
set local role authenticated;
select pg_temp.inhabitants('m-shrink', '98000000-0000-0000-0000-000000000001', 4, false);
select pg_temp.inhabitants('m-split', '98000000-0000-0000-0000-000000000002', 2, true);
reset role;
select is(
  (select array_agg(kind || ':' || animals order by token) from public.claim_activity_notifications()),
  array['inhabitants_removed:2', 'inhabitants_removed:2'],
  'inhabitants leaving tell how many left, once'
);
set local role authenticated;
select pg_temp.inhabitants('m-all-leave', '98000000-0000-0000-0000-000000000001', 4, true);
reset role;
select is(pg_temp.deliver(), array['n-phone:inhabitants_removed:Léa:1', 'o-phone:inhabitants_removed:Léa:1'], 'so does a whole group leaving');

-- Settings.
set local role authenticated;
select pg_temp.act_as(3);
select public.set_activity_notifications(
    '27000000-0000-0000-0000-000000000001', false, true, false, array['96000000-0000-0000-0000-000000000002']::uuid[]
);
select pg_temp.act_as(2);
select pg_temp.session('m-muted', 1);
select pg_temp.occurrence('m-feed', 2, 10, 'completed');
select pg_temp.occurrence('m-water', 1, 13, 'completed');
select pg_temp.inhabitants('m-more', '98000000-0000-0000-0000-000000000003', 3, false);
reset role;
select is(
  pg_temp.deliver(),
  array['n-phone:task:Léa:1', 'o-phone:inhabitants_added:Léa:1', 'o-phone:session:Léa:1', 'o-phone:task:Léa:2'],
  'muting Sessions, inhabitants or one Tâche stops only those, for that participant only'
);

set local role authenticated;
select pg_temp.act_as(3);
select pg_temp.session('n-bureau-attempt', 1);
select is(
  (select array_agg(sessions::text || tasks::text || inhabitants::text) from public.activity_notification_settings),
  array['falsetruefalse'], 'a participant reads their own settings only'
);
select pg_temp.act_as(4);
select throws_ok(
  $$select public.set_activity_notifications('27000000-0000-0000-0000-000000000001', false, false, false, '{}')$$,
  '42501', 'only a participant sets their notifications', 'a stranger cannot set an Aquarium''s notifications'
);
select throws_ok(
  $$select count(*) from public.device_push_tokens$$, '42501', null, 'phones are not readable by clients'
);
select throws_ok(
  $$select count(*) from public.activity_events$$, '42501', null, 'activity is not readable by clients'
);
select throws_ok(
  $$select * from public.claim_activity_notifications()$$, '42501', null, 'only the server claims activity'
);
reset role;
select is(pg_temp.deliver(), array['m-phone:session:-:1', 'm-tablet:session:-:1', 'o-phone:session:-:1'],
  'a participant without a display name is told about as nobody in particular');

-- Phones.
set local role authenticated;
select pg_temp.act_as(2);
select public.unregister_push_token('m-tablet');
select pg_temp.act_as(4);
select public.register_push_token('m-phone');
select pg_temp.act_as(3);
select pg_temp.session('n-session', 1);
reset role;
select is(pg_temp.deliver(), array['o-phone:session:-:1'], 'a phone signed out or signed in to another account is no longer told');
select public.forget_push_tokens(array['o-phone']);
select is((select count(*) from public.device_push_tokens where token = 'o-phone'), 0::bigint, 'a token Firebase no longer knows is forgotten');

set local role authenticated;
select pg_temp.act_as(1);
select public.register_push_token('o-phone');
select pg_temp.act_as(2);
select public.register_push_token('m-' || n) from generate_series(1, 12) as n;
reset role;
select is(
  (select count(*) from public.device_push_tokens where account_id = '17000000-0000-0000-0000-000000000002'),
  10::bigint, 'an account keeps its ten latest phones'
);

-- Delivery was down for two hours: that activity is dropped, not sent late.
insert into public.activity_events (aquarium_id, actor_id, kind, created_at)
values ('27000000-0000-0000-0000-000000000001', '17000000-0000-0000-0000-000000000002', 'session', now() - interval '2 hours');
select is(pg_temp.deliver(), '{}'::text[], 'stale activity is dropped unsent');
select is((select count(*) from public.activity_events), 0::bigint, 'and not kept');

-- Once Vault holds the function's URL and secret, recorded activity asks it to deliver after the commit.
select vault.create_secret('http://functions.invalid/send-activity-notifications', 'aqualog_activity_push_url');
select vault.create_secret('test-secret', 'aqualog_activity_push_secret');
insert into public.activity_events (aquarium_id, kind) values ('27000000-0000-0000-0000-000000000001', 'recovery');
select is(
  (select array_agg(method || ' ' || (headers ->> 'Authorization')) from net.http_request_queue
   where url = 'http://functions.invalid/send-activity-notifications'),
  array['POST Bearer test-secret'], 'recorded activity asks the Edge Function to deliver'
);
delete from public.activity_events;

-- N leaves: their settings go with their membership.
delete from public.aquarium_members
where aquarium_id = '27000000-0000-0000-0000-000000000001' and account_id = '17000000-0000-0000-0000-000000000003';
select is((select count(*) from public.activity_notification_settings), 0::bigint, 'settings leave with the participant');

-- The owner deletes their account: M is told the Aquarium waits, whatever M muted.
set local role authenticated;
select pg_temp.act_as(2);
select public.set_activity_notifications('27000000-0000-0000-0000-000000000001', false, false, false, '{}');
reset role;
delete from auth.users where id = '17000000-0000-0000-0000-000000000001';
select is(
  (select array_agg(distinct kind || ':' || aquarium_name || ':' || coalesce(actor_name, '-')) from public.claim_activity_notifications()),
  array['recovery:Salon:-'], 'Members are told an Aquarium waits for recovery, even with everything muted'
);
select is((select count(*) from public.device_push_tokens where token = 'o-phone'), 0::bigint, 'a deleted account''s phones go with it');

select * from finish();
rollback;
