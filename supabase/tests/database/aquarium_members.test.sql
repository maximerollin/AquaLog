begin;

create extension if not exists pgtap with schema extensions;
select plan(39);

-- O owns « Salon » (shared) and « Bureau » (private); M is a Member of « Salon »; S is a stranger.
insert into auth.users (id, aud, role, email, encrypted_password, created_at, updated_at)
values
  ('12000000-0000-0000-0000-000000000001', 'authenticated', 'authenticated', 'share-owner@example.com', '', now(), now()),
  ('12000000-0000-0000-0000-000000000002', 'authenticated', 'authenticated', 'share-member@example.com', '', now(), now()),
  ('12000000-0000-0000-0000-000000000003', 'authenticated', 'authenticated', 'share-stranger@example.com', '', now(), now()),
  ('12000000-0000-0000-0000-000000000004', 'authenticated', 'authenticated', 'share-4@example.com', '', now(), now()),
  ('12000000-0000-0000-0000-000000000005', 'authenticated', 'authenticated', 'share-5@example.com', '', now(), now()),
  ('12000000-0000-0000-0000-000000000006', 'authenticated', 'authenticated', 'share-6@example.com', '', now(), now()),
  ('12000000-0000-0000-0000-000000000007', 'authenticated', 'authenticated', 'share-7@example.com', '', now(), now());

set local role authenticated;
set local request.jwt.claims = '{"sub":"12000000-0000-0000-0000-000000000001","role":"authenticated"}';

select public.apply_sync_operation(
    'share-salon', 'aquarium', '22000000-0000-0000-0000-000000000001', 'upsert', 1, 0,
    '{"id":"22000000-0000-0000-0000-000000000001","name":"Salon","volume":120,"volume_unit":"liters","created_at_epoch_millis":1,"profile":"established","is_archived":false}'::jsonb
);
select public.apply_sync_operation(
    'share-bureau', 'aquarium', '22000000-0000-0000-0000-000000000002', 'upsert', 1, 0,
    '{"id":"22000000-0000-0000-0000-000000000002","name":"Bureau","volume":60,"volume_unit":"liters","created_at_epoch_millis":1,"profile":"established","is_archived":false}'::jsonb
);
select public.apply_sync_operation(
    'share-parameter', 'parameter_definition', '32000000-0000-0000-0000-000000000001', 'upsert', 1, 0,
    '{"id":"32000000-0000-0000-0000-000000000001","aquarium_id":"22000000-0000-0000-0000-000000000001","parameter":"temperature","is_active":true,"position":0,"unit":"°C","precision":1,"indicative_minimum":23,"indicative_maximum":27}'::jsonb
);
select public.apply_sync_operation(
    'share-owner-session', 'session', '42000000-0000-0000-0000-000000000001', 'upsert', 1, 0,
    '{"id":"42000000-0000-0000-0000-000000000001","aquarium_id":"22000000-0000-0000-0000-000000000001","occurred_at_epoch_millis":100,"created_at_epoch_millis":100}'::jsonb
);
select public.apply_sync_operation(
    'share-bureau-session', 'session', '42000000-0000-0000-0000-000000000002', 'upsert', 1, 0,
    '{"id":"42000000-0000-0000-0000-000000000002","aquarium_id":"22000000-0000-0000-0000-000000000002","occurred_at_epoch_millis":100,"created_at_epoch_millis":100}'::jsonb
);

select results_eq(
  $$select aquarium_id::text, role from public.aquarium_members order by aquarium_id$$,
  $$values ('22000000-0000-0000-0000-000000000001', 'owner'), ('22000000-0000-0000-0000-000000000002', 'owner')$$,
  'a new Aquarium has its owner as participant'
);
select is(
  (select created_by::text from public.sessions where id = '42000000-0000-0000-0000-000000000001'),
  '12000000-0000-0000-0000-000000000001',
  'the owner is the author of their Session'
);
select lives_ok(
  $$insert into public.profiles (account_id, display_name) values ('12000000-0000-0000-0000-000000000001', 'Max')$$,
  'an account creates its profile'
);
select throws_ok(
  $$insert into public.profiles (account_id, display_name) values ('12000000-0000-0000-0000-000000000002', 'Pirate')$$,
  '42501', null, 'an account cannot create the profile of another'
);
set local request.jwt.claims = '{"sub":"12000000-0000-0000-0000-000000000002","role":"authenticated"}';
select throws_ok(
  $$select public.apply_sync_operation(
      'share-before-joining', 'session', '42000000-0000-0000-0000-000000000099', 'upsert', 1, 0,
      '{"id":"42000000-0000-0000-0000-000000000099","aquarium_id":"22000000-0000-0000-0000-000000000001","occurred_at_epoch_millis":1,"created_at_epoch_millis":1}'::jsonb
  )$$,
  '42501', null, 'an account cannot write into an Aquarium before joining it'
);

reset role;
insert into public.aquarium_members (aquarium_id, account_id, role)
values ('22000000-0000-0000-0000-000000000001', '12000000-0000-0000-0000-000000000002', 'member');

set local role authenticated;
set local request.jwt.claims = '{"sub":"12000000-0000-0000-0000-000000000002","role":"authenticated"}';

select results_eq(
  $$select name from public.aquariums$$, $$values ('Salon')$$,
  'a Member reads the shared Aquarium and not the private one'
);
select is((select count(*) from public.parameter_definitions), 1::bigint, 'a Member reads its Parameters');
select is((select count(*) from public.sessions), 1::bigint, 'a Member reads its Sessions only');
select is((select count(*) from public.aquarium_members), 2::bigint, 'a Member reads its participants');
select is(
  (select display_name from public.profiles where account_id = '12000000-0000-0000-0000-000000000001'),
  'Max', 'a Member reads the name of a fellow participant'
);

select lives_ok(
  $$select public.apply_sync_operation(
      'member-session', 'session', '42000000-0000-0000-0000-000000000003', 'upsert', 1, 0,
      '{"id":"42000000-0000-0000-0000-000000000003","aquarium_id":"22000000-0000-0000-0000-000000000001","occurred_at_epoch_millis":200,"created_at_epoch_millis":200}'::jsonb
  )$$,
  'a Member records a Session in the shared Aquarium'
);
select results_eq(
  $$select account_id::text, created_by::text, server_version from public.sessions where id = '42000000-0000-0000-0000-000000000003'$$,
  $$values ('12000000-0000-0000-0000-000000000001', '12000000-0000-0000-0000-000000000002', 1::bigint)$$,
  'the Session stays under the owner, authored by the Member'
);
select lives_ok(
  $$select public.apply_sync_operation(
      'member-measurement', 'measurement', '52000000-0000-0000-0000-000000000001', 'upsert', 1, 0,
      '{"id":"52000000-0000-0000-0000-000000000001","session_id":"42000000-0000-0000-0000-000000000003","parameter_definition_id":"32000000-0000-0000-0000-000000000001","value":25.5}'::jsonb
  )$$,
  'a Member records a Measurement'
);
select results_eq(
  $$select account_id::text, created_by::text from public.measurements where id = '52000000-0000-0000-0000-000000000001'$$,
  $$values ('12000000-0000-0000-0000-000000000001', '12000000-0000-0000-0000-000000000002')$$,
  'the Measurement is authored by the Member'
);
select lives_ok(
  $$select public.apply_sync_operation(
      'member-task', 'task', '92000000-0000-0000-0000-000000000011', 'upsert', 1, 0,
      '{"id":"92000000-0000-0000-0000-000000000011","aquarium_id":"22000000-0000-0000-0000-000000000001","title":"Water change","recurrence":"weekly","monthly_anchor_day":10,"maintenance_action_type":"water_change"}'::jsonb
  )$$,
  'a Member creates a Task'
);
select is(
  (select created_by::text from public.tasks where id = '92000000-0000-0000-0000-000000000011'),
  '12000000-0000-0000-0000-000000000002', 'the Task is authored by the Member'
);
select lives_ok(
  $$select public.apply_sync_operation(
      'member-edits-owner-session', 'session', '42000000-0000-0000-0000-000000000001', 'upsert', 1, 1,
      '{"id":"42000000-0000-0000-0000-000000000001","aquarium_id":"22000000-0000-0000-0000-000000000001","occurred_at_epoch_millis":150,"created_at_epoch_millis":100}'::jsonb
  )$$,
  'a Member corrects a Session of the owner'
);
select results_eq(
  $$select occurred_at_epoch_millis, created_by::text, server_version from public.sessions where id = '42000000-0000-0000-0000-000000000001'$$,
  $$values (150::bigint, '12000000-0000-0000-0000-000000000001', 2::bigint)$$,
  'the correction keeps the original author'
);
select lives_ok(
  $$select public.apply_sync_operation(
      'member-edits-owner-session', 'session', '42000000-0000-0000-0000-000000000001', 'upsert', 1, 1,
      '{"id":"42000000-0000-0000-0000-000000000001","aquarium_id":"22000000-0000-0000-0000-000000000001","occurred_at_epoch_millis":150,"created_at_epoch_millis":100}'::jsonb
  )$$,
  'a replayed Member operation is accepted'
);
select is(
  (select server_version from public.sessions where id = '42000000-0000-0000-0000-000000000001'),
  2::bigint, 'a replayed Member operation is applied once'
);
select is(
  (select pg_catalog.current_setting('request.jwt.claim.sub', true)),
  '', 'the caller identity is restored after a Member operation'
);

select throws_ok(
  $$select public.apply_sync_operation(
      'member-into-private', 'session', '42000000-0000-0000-0000-000000000004', 'upsert', 1, 0,
      '{"id":"42000000-0000-0000-0000-000000000004","aquarium_id":"22000000-0000-0000-0000-000000000002","occurred_at_epoch_millis":1,"created_at_epoch_millis":1}'::jsonb
  )$$,
  '42501', null, 'a Member cannot write into an Aquarium it does not share'
);
select throws_ok(
  $$select public.apply_sync_operation(
      'member-moves-session', 'session', '42000000-0000-0000-0000-000000000003', 'upsert', 1, 1,
      '{"id":"42000000-0000-0000-0000-000000000003","aquarium_id":"22000000-0000-0000-0000-000000000002","occurred_at_epoch_millis":1,"created_at_epoch_millis":1}'::jsonb
  )$$,
  '42501', null, 'a Member cannot move a Session to an Aquarium it does not share'
);
select throws_ok(
  $$select public.apply_sync_operation(
      'member-touches-private', 'session', '42000000-0000-0000-0000-000000000002', 'delete', 1, 1, null
  )$$,
  '42501', null, 'a Member cannot delete a Session of a private Aquarium'
);
select throws_ok(
  $$select public.apply_sync_operation(
      'member-deletes-aquarium', 'aquarium', '22000000-0000-0000-0000-000000000001', 'delete', 1, 1, null
  )$$,
  '42501', 'only the owner can delete a shared Aquarium', 'a Member cannot delete the shared Aquarium'
);
select lives_ok(
  $$select public.apply_sync_operation(
      'member-renames', 'aquarium', '22000000-0000-0000-0000-000000000001', 'upsert', 1, 1,
      '{"id":"22000000-0000-0000-0000-000000000001","name":"Salon partagé","volume":120,"volume_unit":"liters","created_at_epoch_millis":1,"profile":"established","is_archived":true}'::jsonb
  )$$,
  'a Member edits the shared Aquarium'
);
select results_eq(
  $$select name, is_archived, account_id::text from public.aquariums where id = '22000000-0000-0000-0000-000000000001'$$,
  $$values ('Salon partagé', false, '12000000-0000-0000-0000-000000000001')$$,
  'a Member edit keeps the owner and the owner''s archive state'
);

select is(
  (select public.pro_covered(a) from public.aquariums a where id = '22000000-0000-0000-0000-000000000001'),
  false, 'the shared Aquarium is not covered while its owner is Free'
);
reset role;
insert into public.pro_entitlements (account_id, product_id, status, valid_until)
values ('12000000-0000-0000-0000-000000000001', 'aqualog_pro_annual', 'active', now() + interval '30 days');
set local role authenticated;
select is(
  (select public.pro_covered(a) from public.aquariums a where id = '22000000-0000-0000-0000-000000000001'),
  true, 'the owner''s Pro covers the shared Aquarium for the Member'
);
reset role;
update public.pro_entitlements set valid_until = now() - interval '1 day'
where account_id = '12000000-0000-0000-0000-000000000001';
set local role authenticated;
select is(
  (select public.pro_covered(a) from public.aquariums a where id = '22000000-0000-0000-0000-000000000001'),
  false, 'an expired annual Pro no longer covers the Aquarium'
);

set local request.jwt.claims = '{"sub":"12000000-0000-0000-0000-000000000003","role":"authenticated"}';

select is((select count(*) from public.aquariums), 0::bigint, 'a stranger reads no Aquarium');
select is((select count(*) from public.sessions), 0::bigint, 'a stranger reads no Session');
select is((select count(*) from public.aquarium_members), 0::bigint, 'a stranger reads no participant');
select is((select count(*) from public.profiles), 0::bigint, 'a stranger reads no profile');
select throws_ok(
  $$select public.apply_sync_operation(
      'stranger-session', 'session', '42000000-0000-0000-0000-000000000005', 'upsert', 1, 0,
      '{"id":"42000000-0000-0000-0000-000000000005","aquarium_id":"22000000-0000-0000-0000-000000000001","occurred_at_epoch_millis":1,"created_at_epoch_millis":1}'::jsonb
  )$$,
  '42501', null, 'a stranger cannot write into the shared Aquarium'
);
reset role;
update public.pro_entitlements set valid_until = now() + interval '30 days'
where account_id = '12000000-0000-0000-0000-000000000001';
set local role authenticated;
select is(
  public.pro_covered(jsonb_populate_record(
      null::public.aquariums,
      '{"id":"22000000-0000-0000-0000-000000000001","account_id":"12000000-0000-0000-0000-000000000001"}'
  )),
  false, 'a stranger cannot learn the coverage of an Aquarium it does not share'
);

reset role;
insert into public.aquarium_members (aquarium_id, account_id, role)
values
  ('22000000-0000-0000-0000-000000000001', '12000000-0000-0000-0000-000000000003', 'member'),
  ('22000000-0000-0000-0000-000000000001', '12000000-0000-0000-0000-000000000004', 'member'),
  ('22000000-0000-0000-0000-000000000001', '12000000-0000-0000-0000-000000000005', 'member'),
  ('22000000-0000-0000-0000-000000000001', '12000000-0000-0000-0000-000000000006', 'member');
select is(
  (select count(*) from public.aquarium_members where aquarium_id = '22000000-0000-0000-0000-000000000001'),
  6::bigint, 'an Aquarium accepts six participants'
);
select throws_ok(
  $$insert into public.aquarium_members (aquarium_id, account_id, role)
    values ('22000000-0000-0000-0000-000000000001', '12000000-0000-0000-0000-000000000007', 'member')$$,
  '23514', 'an Aquarium has at most six participants', 'a seventh participant is refused'
);
select throws_ok(
  $$insert into public.aquarium_members (aquarium_id, account_id, role)
    values ('22000000-0000-0000-0000-000000000002', '12000000-0000-0000-0000-000000000007', 'owner')$$,
  '23505', null, 'an Aquarium has only one owner'
);

select * from finish();
rollback;
