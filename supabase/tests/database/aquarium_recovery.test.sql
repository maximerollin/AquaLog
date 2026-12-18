begin;

create extension if not exists pgtap with schema extensions;
select plan(38);

-- O owns « Salon » (shared with M and N) and « Bureau » (private). P owns « Cuisine », shared with N.
-- Q owns « Garage », shared with K. R owns « Véranda », shared with N, and deletes it through the app.
-- S participates in nothing.
insert into auth.users (id, aud, role, email, encrypted_password, created_at, updated_at)
select ('15000000-0000-0000-0000-00000000000' || n)::uuid, 'authenticated', 'authenticated',
       'recover-' || n || '@example.com', '', now(), now()
from generate_series(1, 9) as n;

create function pg_temp.act_as(p_number int) returns void language sql as $$
    select set_config('request.jwt.claims',
        json_build_object('sub', '15000000-0000-0000-0000-00000000000' || p_number, 'role', 'authenticated')::text, true);
$$;

create function pg_temp.aquarium(p_key text, p_id text, p_name text) returns void language sql as $$
    select public.apply_sync_operation(
        p_key, 'aquarium', p_id::uuid, 'upsert', 1, 0,
        json_build_object('id', p_id, 'name', p_name, 'volume', 60, 'volume_unit', 'liters',
            'created_at_epoch_millis', 1, 'profile', 'established', 'is_archived', false)::jsonb
    );
$$;

create function pg_temp.session(p_key text, p_id text, p_aquarium_id text) returns void language sql as $$
    select public.apply_sync_operation(
        p_key, 'session', p_id::uuid, 'upsert', 1, 0,
        json_build_object('id', p_id, 'aquarium_id', p_aquarium_id,
            'occurred_at_epoch_millis', 100, 'created_at_epoch_millis', 100)::jsonb
    );
$$;

-- Rows of every kind in one Aquarium, whatever account holds them.
create function pg_temp.rows_of(p_aquarium_id text, p_account_id uuid) returns bigint language sql as $$
    select (select count(*) from public.aquariums where id = p_aquarium_id::uuid and account_id = p_account_id)
         + (select count(*) from public.parameter_definitions where aquarium_id = p_aquarium_id::uuid and account_id = p_account_id)
         + (select count(*) from public.sessions where aquarium_id = p_aquarium_id::uuid and account_id = p_account_id)
         + (select count(*) from public.measurements c join public.sessions s on s.id = c.session_id
            where s.aquarium_id = p_aquarium_id::uuid and c.account_id = p_account_id)
         + (select count(*) from public.tasks where aquarium_id = p_aquarium_id::uuid and account_id = p_account_id)
         + (select count(*) from public.task_occurrences where aquarium_id = p_aquarium_id::uuid and account_id = p_account_id);
$$;

create temporary table tenants (name text primary key, account_id uuid);

set local role authenticated;
select pg_temp.act_as(1);
select pg_temp.aquarium('o-salon', '25000000-0000-0000-0000-000000000001', 'Salon');
select pg_temp.aquarium('o-bureau', '25000000-0000-0000-0000-000000000002', 'Bureau');
select public.apply_sync_operation(
    'o-parameter', 'parameter_definition', '35000000-0000-0000-0000-000000000001', 'upsert', 1, 0,
    '{"id":"35000000-0000-0000-0000-000000000001","aquarium_id":"25000000-0000-0000-0000-000000000001","parameter":"temperature","is_active":true,"position":0,"unit":"°C","precision":1,"indicative_minimum":23,"indicative_maximum":27}'::jsonb
);
select pg_temp.session('o-session', '45000000-0000-0000-0000-000000000001', '25000000-0000-0000-0000-000000000001');
select public.apply_sync_operation(
    'o-measurement', 'measurement', '55000000-0000-0000-0000-000000000001', 'upsert', 1, 0,
    '{"id":"55000000-0000-0000-0000-000000000001","session_id":"45000000-0000-0000-0000-000000000001","parameter_definition_id":"35000000-0000-0000-0000-000000000001","value":25.5}'::jsonb
);
select public.apply_sync_operation(
    'o-task', 'task', '95000000-0000-0000-0000-000000000001', 'upsert', 1, 0,
    '{"id":"95000000-0000-0000-0000-000000000001","aquarium_id":"25000000-0000-0000-0000-000000000001","title":"Water change","recurrence":"weekly","monthly_anchor_day":10,"maintenance_action_type":"water_change"}'::jsonb
);
select public.apply_sync_operation(
    'o-occurrence', 'task_occurrence', '96000000-0000-0000-0000-000000000001', 'upsert', 1, 0,
    '{"id":"96000000-0000-0000-0000-000000000001","task_id":"95000000-0000-0000-0000-000000000001","aquarium_id":"25000000-0000-0000-0000-000000000001","title":"Water change","due_year":2027,"due_month":1,"due_day":10,"minute_of_day":null,"time_zone_id":"Europe/Paris","resolution":null,"resolved_at_epoch_millis":null,"maintenance_action_type":"water_change"}'::jsonb
);
select pg_temp.session('o-bureau-session', '45000000-0000-0000-0000-000000000002', '25000000-0000-0000-0000-000000000002');
select pg_temp.act_as(5);
select pg_temp.aquarium('p-cuisine', '25000000-0000-0000-0000-000000000003', 'Cuisine');
select pg_temp.session('p-session', '45000000-0000-0000-0000-000000000004', '25000000-0000-0000-0000-000000000003');
select pg_temp.act_as(6);
select pg_temp.aquarium('q-garage', '25000000-0000-0000-0000-000000000004', 'Garage');
select pg_temp.act_as(8);
select pg_temp.aquarium('r-veranda', '25000000-0000-0000-0000-000000000005', 'Véranda');

reset role;
insert into public.aquarium_members (aquarium_id, account_id, role)
values
  ('25000000-0000-0000-0000-000000000001', '15000000-0000-0000-0000-000000000002', 'member'),
  ('25000000-0000-0000-0000-000000000001', '15000000-0000-0000-0000-000000000003', 'member'),
  ('25000000-0000-0000-0000-000000000003', '15000000-0000-0000-0000-000000000003', 'member'),
  ('25000000-0000-0000-0000-000000000004', '15000000-0000-0000-0000-000000000007', 'member'),
  ('25000000-0000-0000-0000-000000000005', '15000000-0000-0000-0000-000000000003', 'member');
insert into public.profiles (account_id, display_name)
values ('15000000-0000-0000-0000-000000000001', 'Max'), ('15000000-0000-0000-0000-000000000002', 'Léa');
insert into public.aquarium_invitations (aquarium_id, token_hash, expires_at)
values ('25000000-0000-0000-0000-000000000001', '\x01', now() + interval '7 days');
insert into public.pro_entitlements (account_id, product_id, status, valid_until)
values ('15000000-0000-0000-0000-000000000001', 'aqualog_pro_annual', 'active', now() + interval '30 days');

set local role authenticated;
select pg_temp.act_as(2);
select pg_temp.session('m-session', '45000000-0000-0000-0000-000000000003', '25000000-0000-0000-0000-000000000001');
select ok(
  (select public.pro_covered(a) from public.aquariums a where id = '25000000-0000-0000-0000-000000000001'),
  'before: the owner''s Pro covers the Members'
);

-- The owner deletes their account.
reset role;
delete from auth.users where id = '15000000-0000-0000-0000-000000000001';
insert into tenants select 'salon', account_id from public.aquariums where id = '25000000-0000-0000-0000-000000000001';

select ok(
  (select awaiting_recovery_since is not null from public.aquariums where id = '25000000-0000-0000-0000-000000000001'),
  'a shared Aquarium outlives its owner, waiting for recovery'
);
select ok(
  (select account_id from tenants where name = 'salon') not in (select id from auth.users),
  'it is held by no account while it waits'
);
select is(
  pg_temp.rows_of('25000000-0000-0000-0000-000000000001', (select account_id from tenants where name = 'salon')),
  7::bigint, 'every row of the Aquarium moved with it'
);
select is(
  (select count(*) from public.aquariums where id = '25000000-0000-0000-0000-000000000002')
    + (select count(*) from public.sessions where id = '45000000-0000-0000-0000-000000000002'),
  0::bigint, 'an Aquarium nobody else participates in is deleted with the account, as before'
);
select is(
  (select count(*) from public.aquariums where account_id = '15000000-0000-0000-0000-000000000001')
    + (select count(*) from public.sessions where account_id = '15000000-0000-0000-0000-000000000001')
    + (select count(*) from public.measurements where account_id = '15000000-0000-0000-0000-000000000001')
    + (select count(*) from public.sync_operation_receipts where account_id = '15000000-0000-0000-0000-000000000001'),
  0::bigint, 'nothing keeps the deleted account''s identifier'
);
select results_eq(
  $$select account_id::text, role from public.aquarium_members
    where aquarium_id = '25000000-0000-0000-0000-000000000001' order by account_id$$,
  $$values ('15000000-0000-0000-0000-000000000002', 'member'), ('15000000-0000-0000-0000-000000000003', 'member')$$,
  'the Members stay, with no owner'
);
select is(
  (select count(*) from public.aquarium_invitations where aquarium_id = '25000000-0000-0000-0000-000000000001'),
  0::bigint, 'the owner''s invitation is gone'
);
select is(
  (select created_by from public.sessions where id = '45000000-0000-0000-0000-000000000001'),
  null, 'the deleted owner''s Session stays, with no author'
);
select is(
  (select created_by::text from public.sessions where id = '45000000-0000-0000-0000-000000000003'),
  '15000000-0000-0000-0000-000000000002', 'a Member''s Session keeps its author'
);
select is(
  (select count(*) from public.profiles where account_id = '15000000-0000-0000-0000-000000000001'),
  0::bigint, 'the deleted owner''s name is gone'
);

set local role authenticated;
select pg_temp.act_as(2);
select ok(
  not (select public.pro_covered(a) from public.aquariums a where id = '25000000-0000-0000-0000-000000000001'),
  'while it waits, no Pro covers the Aquarium'
);
select is(
  (select count(*) from public.sessions where aquarium_id = '25000000-0000-0000-0000-000000000001'),
  2::bigint, 'a Member still reads the Aquarium'
);
select lives_ok(
  $$select pg_temp.session('m-waiting', '45000000-0000-0000-0000-000000000005', '25000000-0000-0000-0000-000000000001')$$,
  'a Member still records Sessions while it waits'
);
select is(
  public.create_aquarium_invitation('25000000-0000-0000-0000-000000000001')->>'status',
  'unavailable', 'nobody can invite while it waits'
);
select throws_ok(
  $$select public.remove_aquarium_member('25000000-0000-0000-0000-000000000001', '15000000-0000-0000-0000-000000000003')$$,
  '42501', null, 'nobody can remove a Member while it waits'
);

select pg_temp.act_as(4);
select is(
  public.recover_aquarium('25000000-0000-0000-0000-000000000001')->>'status',
  'unavailable', 'an account outside the Aquarium cannot recover it'
);

select pg_temp.act_as(2);
select is(
  public.recover_aquarium('25000000-0000-0000-0000-000000000001')->>'status',
  'recovered', 'the first Member to accept recovers the Aquarium'
);

reset role;
select is(
  pg_temp.rows_of('25000000-0000-0000-0000-000000000001', '15000000-0000-0000-0000-000000000002'),
  8::bigint, 'every row of the Aquarium now belongs to the Member who recovered it'
);
select is(
  (select awaiting_recovery_since from public.aquariums where id = '25000000-0000-0000-0000-000000000001'),
  null, 'it no longer waits'
);
select results_eq(
  $$select account_id::text, role from public.aquarium_members
    where aquarium_id = '25000000-0000-0000-0000-000000000001' order by account_id$$,
  $$values ('15000000-0000-0000-0000-000000000002', 'owner'), ('15000000-0000-0000-0000-000000000003', 'member')$$,
  'the Member who recovered it is the owner, the other stays a Member'
);
select is(
  (select count(*) from public.sync_operation_receipts where account_id = (select account_id from tenants where name = 'salon')),
  0::bigint, 'nothing is left under the waiting tenant'
);

set local role authenticated;
select pg_temp.act_as(3);
select is(
  public.recover_aquarium('25000000-0000-0000-0000-000000000001')->>'status',
  'taken', 'a second Member is told someone recovered it first'
);
select pg_temp.act_as(2);
select is(
  public.recover_aquarium('25000000-0000-0000-0000-000000000001')->>'status',
  'recovered', 'recovering again is harmless'
);
select is(
  public.create_aquarium_invitation('25000000-0000-0000-0000-000000000001')->>'status',
  'created', 'the new owner can invite'
);
select lives_ok(
  $$select pg_temp.session('m-owner', '45000000-0000-0000-0000-000000000006', '25000000-0000-0000-0000-000000000001')$$,
  'the new owner keeps recording Sessions'
);

-- The only Member declines: « Cuisine » is deleted.
reset role;
delete from auth.users where id = '15000000-0000-0000-0000-000000000005';
insert into tenants select 'cuisine', account_id from public.aquariums where id = '25000000-0000-0000-0000-000000000003';
select ok(
  (select awaiting_recovery_since is not null from public.aquariums where id = '25000000-0000-0000-0000-000000000003'),
  'an Aquarium shared with one Member waits too'
);
set local role authenticated;
select pg_temp.act_as(3);
select lives_ok(
  $$select public.leave_aquarium('25000000-0000-0000-0000-000000000003')$$,
  'a Member declines by leaving'
);
reset role;
select is(
  pg_temp.rows_of('25000000-0000-0000-0000-000000000003', (select account_id from tenants where name = 'cuisine')),
  0::bigint, 'when the last Member leaves, the Aquarium is deleted with everything in it'
);
select is(
  (select count(*) from public.sync_operation_receipts where account_id = (select account_id from tenants where name = 'cuisine')),
  0::bigint, 'and so are its sync receipts'
);
select ok(
  exists (select 1 from public.aquariums where id = '25000000-0000-0000-0000-000000000001'),
  'the Member''s other shared Aquarium is untouched'
);

-- The only Member of « Garage » deletes their account while it waits.
delete from auth.users where id = '15000000-0000-0000-0000-000000000006';
select ok(
  exists (select 1 from public.aquariums where id = '25000000-0000-0000-0000-000000000004'),
  '« Garage » waits for its Member'
);
delete from auth.users where id = '15000000-0000-0000-0000-000000000007';
select ok(
  not exists (select 1 from public.aquariums where id = '25000000-0000-0000-0000-000000000004'),
  'a waiting Aquarium whose last Member deletes their account is deleted'
);

-- R deletes their account from the app: delete_account_data runs first, then the account is deleted.
set local role authenticated;
select pg_temp.act_as(8);
select lives_ok($$select public.delete_account_data('erase-r')$$, 'the app erases the account''s data');
reset role;
select ok(
  (select awaiting_recovery_since is not null and account_id <> '15000000-0000-0000-0000-000000000008'
   from public.aquariums where id = '25000000-0000-0000-0000-000000000005'),
  'the app''s deletion also keeps a shared Aquarium for its Members'
);
select lives_ok(
  $$delete from auth.users where id = '15000000-0000-0000-0000-000000000008'$$,
  'then deleting the account itself goes through'
);
select ok(
  exists (select 1 from public.aquarium_members
          where aquarium_id = '25000000-0000-0000-0000-000000000005' and account_id = '15000000-0000-0000-0000-000000000003'),
  'and its Member still has it'
);

set local role anon;
select throws_ok(
  $$select public.recover_aquarium('25000000-0000-0000-0000-000000000005')$$,
  '42501', null, 'a signed-out caller cannot recover an Aquarium'
);

select * from finish();
rollback;
