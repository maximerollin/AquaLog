begin;

create extension if not exists pgtap with schema extensions;
select plan(5);

insert into auth.users (id, aud, role, email, encrypted_password, created_at, updated_at)
values ('10000000-0000-0000-0000-000000000095', 'authenticated', 'authenticated', 'intervals@example.com', '', now(), now());

set local role authenticated;
set local request.jwt.claims = '{"sub":"10000000-0000-0000-0000-000000000095","role":"authenticated"}';

select public.apply_sync_operation(
    'interval-aquarium', 'aquarium', '95000000-0000-0000-0000-000000000001', 'upsert', 1, 0,
    '{"id":"95000000-0000-0000-0000-000000000001","name":"Salon","volume":120,"volume_unit":"liters","created_at_epoch_millis":1,"profile":"established","is_archived":false}'::jsonb
);
select public.apply_sync_operation(
    'interval-create', 'task', '96000000-0000-0000-0000-000000000001', 'upsert', 2, 0,
    '{"id":"96000000-0000-0000-0000-000000000001","aquarium_id":"95000000-0000-0000-0000-000000000001","title":"Feed the fry","recurrence":"every_n_days","monthly_anchor_day":10,"maintenance_action_type":null,"interval_days":3,"counts_from":"done"}'::jsonb
);
select results_eq(
  $$select recurrence, interval_days, counts_from from public.tasks where id = '96000000-0000-0000-0000-000000000001'$$,
  $$values ('every_n_days'::text, 3, 'done'::text)$$,
  'an every-3-days task counting from the done day is stored'
);

-- An app from before these fields renames the Task: it sends neither field.
select public.apply_sync_operation(
    'interval-old-app-rename', 'task', '96000000-0000-0000-0000-000000000001', 'upsert', 3, 1,
    '{"id":"96000000-0000-0000-0000-000000000001","aquarium_id":"95000000-0000-0000-0000-000000000001","title":"Feed the babies","recurrence":"every_n_days","monthly_anchor_day":10,"maintenance_action_type":null}'::jsonb
);
select results_eq(
  $$select title, interval_days, counts_from from public.tasks where id = '96000000-0000-0000-0000-000000000001'$$,
  $$values ('Feed the babies'::text, 3, 'done'::text)$$,
  'an upsert without the new fields keeps them'
);

select public.apply_sync_operation(
    'interval-old-app-create', 'task', '96000000-0000-0000-0000-000000000002', 'upsert', 4, 0,
    '{"id":"96000000-0000-0000-0000-000000000002","aquarium_id":"95000000-0000-0000-0000-000000000001","title":"Clean filter","recurrence":"weekly","monthly_anchor_day":1,"maintenance_action_type":null}'::jsonb
);
select results_eq(
  $$select interval_days, counts_from from public.tasks where id = '96000000-0000-0000-0000-000000000002'$$,
  $$values (null::integer, 'due'::text)$$,
  'a task from an older app keeps a fixed rhythm'
);

select throws_ok(
  $$select public.apply_sync_operation(
      'interval-missing', 'task', '96000000-0000-0000-0000-000000000003', 'upsert', 5, 0,
      '{"id":"96000000-0000-0000-0000-000000000003","aquarium_id":"95000000-0000-0000-0000-000000000001","title":"No interval","recurrence":"every_n_days","monthly_anchor_day":1,"maintenance_action_type":null}'::jsonb
  )$$,
  '23514',
  null,
  'an every-n-days task needs its interval'
);
select throws_ok(
  $$select public.apply_sync_operation(
      'interval-too-long', 'task', '96000000-0000-0000-0000-000000000004', 'upsert', 6, 0,
      '{"id":"96000000-0000-0000-0000-000000000004","aquarium_id":"95000000-0000-0000-0000-000000000001","title":"Too long","recurrence":"every_n_days","monthly_anchor_day":1,"maintenance_action_type":null,"interval_days":61}'::jsonb
  )$$,
  '23514',
  null,
  'an interval stays within 2 to 60 days'
);

select * from finish();
rollback;
