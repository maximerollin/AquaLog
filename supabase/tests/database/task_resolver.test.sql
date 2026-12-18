begin;

create extension if not exists pgtap with schema extensions;
select plan(10);

-- O owns « Salon », shared with M. Its weekly Tâche « Water change » is due on 10 January.
insert into auth.users (id, aud, role, email, encrypted_password, created_at, updated_at)
select ('16000000-0000-0000-0000-00000000000' || n)::uuid, 'authenticated', 'authenticated',
       'resolver-' || n || '@example.com', '', now(), now()
from generate_series(1, 2) as n;

create function pg_temp.act_as(p_number int) returns void language sql as $$
    select set_config('request.jwt.claims',
        json_build_object('sub', '16000000-0000-0000-0000-00000000000' || p_number, 'role', 'authenticated')::text, true);
$$;

-- p_occurrence is the last digit of the Occurrence id, p_day its due day in January 2027.
create function pg_temp.occurrence(
    p_key text, p_occurrence int, p_day int, p_resolution text, p_resolved_at bigint, p_title text default 'Water change'
) returns void language sql as $$
    select public.apply_sync_operation(
        p_key, 'task_occurrence', ('96100000-0000-0000-0000-00000000000' || p_occurrence)::uuid, 'upsert', 1, 0,
        json_build_object('id', '96100000-0000-0000-0000-00000000000' || p_occurrence,
            'task_id', '95100000-0000-0000-0000-000000000001', 'aquarium_id', '26000000-0000-0000-0000-000000000001',
            'title', p_title, 'due_year', 2027, 'due_month', 1, 'due_day', p_day, 'minute_of_day', null,
            'time_zone_id', 'Europe/Paris', 'resolution', p_resolution, 'resolved_at_epoch_millis', p_resolved_at,
            'maintenance_action_type', 'water_change', 'resolved_by', '16000000-0000-0000-0000-000000000001')::jsonb
    );
$$;

create function pg_temp.resolver(p_occurrence int) returns uuid language sql as $$
    select resolved_by from public.task_occurrences where id = ('96100000-0000-0000-0000-00000000000' || p_occurrence)::uuid;
$$;

set local role authenticated;
select pg_temp.act_as(1);
select public.apply_sync_operation(
    'o-salon', 'aquarium', '26000000-0000-0000-0000-000000000001', 'upsert', 1, 0,
    '{"id":"26000000-0000-0000-0000-000000000001","name":"Salon","volume":60,"volume_unit":"liters","created_at_epoch_millis":1,"profile":"established","is_archived":false}'::jsonb
);
select public.apply_sync_operation(
    'o-task', 'task', '95100000-0000-0000-0000-000000000001', 'upsert', 1, 0,
    '{"id":"95100000-0000-0000-0000-000000000001","aquarium_id":"26000000-0000-0000-0000-000000000001","title":"Water change","recurrence":"weekly","monthly_anchor_day":10,"maintenance_action_type":"water_change"}'::jsonb
);
select pg_temp.occurrence('o-first', 1, 10, null, null);

reset role;
insert into public.aquarium_members (aquarium_id, account_id, role)
values ('26000000-0000-0000-0000-000000000001', '16000000-0000-0000-0000-000000000002', 'member');
set local role authenticated;

select is(pg_temp.resolver(1), null::uuid, 'a pending Occurrence has no resolver, whatever the payload says');

-- M does the Tâche: the Occurrence is resolved and the next one created, from M's phone.
select pg_temp.act_as(2);
select pg_temp.occurrence('m-done', 1, 10, 'completed', 1000);
select pg_temp.occurrence('m-next', 2, 17, null, null);
select is(pg_temp.resolver(1), '16000000-0000-0000-0000-000000000002'::uuid, 'the Member who did the Tâche resolved it');
select is(
  (select created_by from public.task_occurrences where id = '96100000-0000-0000-0000-000000000001'),
  '16000000-0000-0000-0000-000000000001'::uuid, 'and the owner still created it'
);

-- Offline, O did the same Tâche later and creates the same next Occurrence: the later write wins, nothing doubles.
select pg_temp.act_as(1);
select pg_temp.occurrence('o-done', 1, 10, 'completed', 2000);
select pg_temp.occurrence('o-next', 2, 17, null, null);
select is(pg_temp.resolver(1), '16000000-0000-0000-0000-000000000001'::uuid, 'the last one to resolve it is its resolver');
select is(
  (select count(*) from public.task_occurrences where task_id = '95100000-0000-0000-0000-000000000001' and due_day = 17),
  1::bigint, 'two participants doing the same Tâche offline make one next Occurrence'
);

-- Renaming a resolved Occurrence keeps who resolved it.
select pg_temp.act_as(2);
select pg_temp.occurrence('m-rename', 1, 10, 'completed', 2000, 'Big water change');
select is(pg_temp.resolver(1), '16000000-0000-0000-0000-000000000001'::uuid, 'an edit that keeps the resolution keeps the resolver');

-- Undone, then done again by M.
select pg_temp.occurrence('m-undo', 1, 10, null, null);
select is(pg_temp.resolver(1), null::uuid, 'an Occurrence pending again has no resolver');
select pg_temp.occurrence('m-redo', 1, 10, 'ignored', 3000);
select is(pg_temp.resolver(1), '16000000-0000-0000-0000-000000000002'::uuid, 'skipping it makes the Member its resolver too');

-- M deletes their account: what they did stays, done by nobody (« Ancien participant »).
reset role;
delete from auth.users where id = '16000000-0000-0000-0000-000000000002';
select ok(
  (select resolution = 'ignored' from public.task_occurrences where id = '96100000-0000-0000-0000-000000000001'),
  'a deleted participant''s resolution stays in the Aquarium'
);
select is(pg_temp.resolver(1), null::uuid, 'with no resolver');

select * from finish();
rollback;
