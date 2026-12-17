begin;

create extension if not exists pgtap with schema extensions;
select plan(46);

-- O owns « Salon » and « Bureau »; M is invited; F already has two Aquariums; 4 to 7 fill « Salon ».
insert into auth.users (id, aud, role, email, encrypted_password, created_at, updated_at)
select ('13000000-0000-0000-0000-00000000000' || n)::uuid, 'authenticated', 'authenticated',
       'invite-' || n || '@example.com', '', now(), now()
from generate_series(1, 7) as n;

insert into public.aquariums (id, account_id, name, volume, volume_unit, created_at_epoch_millis, profile)
values
  ('23000000-0000-0000-0000-000000000001', '13000000-0000-0000-0000-000000000001', 'Salon', 120, 'liters', 1, 'established'),
  ('23000000-0000-0000-0000-000000000002', '13000000-0000-0000-0000-000000000001', 'Bureau', 60, 'liters', 1, 'established'),
  ('23000000-0000-0000-0000-000000000003', '13000000-0000-0000-0000-000000000003', 'Un', 60, 'liters', 1, 'established'),
  ('23000000-0000-0000-0000-000000000004', '13000000-0000-0000-0000-000000000003', 'Deux', 60, 'liters', 1, 'established');

create temporary table links (name text primary key, token text);
grant all on links to authenticated;

-- Acting as an account: the same claims PostgREST sets.
create function pg_temp.act_as(p_number int) returns void language sql as $$
    select set_config('request.jwt.claims',
        json_build_object('sub', '13000000-0000-0000-0000-00000000000' || p_number, 'role', 'authenticated')::text, true);
$$;

set local role anon;
select throws_ok(
  $$select public.create_aquarium_invitation('23000000-0000-0000-0000-000000000001')$$,
  '42501', null, 'a signed-out caller cannot create an invitation'
);
select throws_ok(
  $$select public.preview_aquarium_invitation('anything')$$,
  '42501', null, 'a signed-out caller cannot read an invitation'
);

set local role authenticated;
select pg_temp.act_as(1);
select is(
  public.create_aquarium_invitation('23000000-0000-0000-0000-000000000001')->>'status',
  'name_required', 'the owner needs a name before inviting'
);
insert into public.profiles (account_id, display_name) values ('13000000-0000-0000-0000-000000000001', 'Max');
insert into links select 'first', public.create_aquarium_invitation('23000000-0000-0000-0000-000000000001')->>'token';
select matches((select token from links where name = 'first'), '^[A-Za-z0-9_-]{32}$', 'the token is URL-safe');
select throws_ok(
  $$select * from public.aquarium_invitations$$, '42501', null, 'invitations are not readable, even by the owner'
);
select is(
  public.preview_aquarium_invitation((select token from links where name = 'first'))->>'status',
  'owner', 'the owner opening their own link is recognised'
);
select is(
  public.accept_aquarium_invitation((select token from links where name = 'first'))->>'status',
  'owner', 'the owner cannot join their own Aquarium'
);

reset role;
select is(
  (select count(*) from public.aquarium_invitations
   where position((select token from links where name = 'first') in aquarium_invitations::text) > 0),
  0::bigint, 'the token itself is not stored'
);
select ok(
  (select expires_at between now() + interval '6 days 23 hours' and now() + interval '7 days 1 hour'
   from public.aquarium_invitations),
  'an invitation lasts seven days'
);
set local role authenticated;

select pg_temp.act_as(2);
select is(
  public.create_aquarium_invitation('23000000-0000-0000-0000-000000000001')->>'status',
  'unavailable', 'a stranger cannot invite'
);
select throws_ok(
  $$select public.revoke_aquarium_invitation('23000000-0000-0000-0000-000000000001')$$,
  '42501', null, 'a stranger cannot revoke'
);
select is(public.preview_aquarium_invitation('unknown'), '{"status":"invalid"}'::jsonb, 'an unknown token is invalid');
select is(public.accept_aquarium_invitation(null), '{"status":"invalid"}'::jsonb, 'a missing token is invalid');
select results_eq(
  $$select s->>'status', s->>'aquarium_name', s->>'owner_name', s->>'aquarium_id'
    from public.preview_aquarium_invitation((select token from links where name = 'first')) as s$$,
  $$values ('ready', 'Salon', 'Max', '23000000-0000-0000-0000-000000000001')$$,
  'the invited account sees the Aquarium and its owner'
);
select is((select count(*) from public.aquariums), 0::bigint, 'the preview gives no access');
select is(
  public.accept_aquarium_invitation((select token from links where name = 'first'))->>'status',
  'name_required', 'a Member needs a name before joining'
);
select is((select count(*) from public.aquariums), 0::bigint, 'joining without a name gives no access');
insert into public.profiles (account_id, display_name) values ('13000000-0000-0000-0000-000000000002', 'Léa');
select is(
  public.accept_aquarium_invitation((select token from links where name = 'first'))->>'status',
  'joined', 'the invited account joins'
);
select results_eq($$select name from public.aquariums$$, $$values ('Salon')$$, 'and reads that Aquarium only');
select is(
  public.accept_aquarium_invitation((select token from links where name = 'first'))->>'status',
  'already_member', 'accepting twice changes nothing'
);
select is(
  public.create_aquarium_invitation('23000000-0000-0000-0000-000000000001')->>'status',
  'unavailable', 'a Member cannot invite'
);
select throws_ok(
  $$select public.remove_aquarium_member('23000000-0000-0000-0000-000000000001', '13000000-0000-0000-0000-000000000001')$$,
  '42501', null, 'a Member cannot remove anyone'
);

-- Free limit: F owns two Aquariums already.
select pg_temp.act_as(3);
insert into public.profiles (account_id, display_name) values ('13000000-0000-0000-0000-000000000003', 'Fay');
select is(
  public.accept_aquarium_invitation((select token from links where name = 'first'))->>'status',
  'aquarium_limit', 'a Free account with two Aquariums cannot join a third'
);
select is((select count(*) from public.aquariums), 2::bigint, 'and keeps its two Aquariums');
reset role;
insert into public.pro_entitlements (account_id, product_id, status, valid_until)
values ('13000000-0000-0000-0000-000000000003', 'aqualog_pro_annual', 'active', now() - interval '1 day');
set local role authenticated;
select is(
  public.preview_aquarium_invitation((select token from links where name = 'first'))->>'status',
  'aquarium_limit', 'an expired Pro does not lift the limit'
);
reset role;
update public.pro_entitlements set valid_until = now() + interval '30 days'
where account_id = '13000000-0000-0000-0000-000000000003';
set local role authenticated;
select is(
  public.accept_aquarium_invitation((select token from links where name = 'first'))->>'status',
  'joined', 'Pro lifts the limit'
);
select lives_ok(
  $$select public.leave_aquarium('23000000-0000-0000-0000-000000000001')$$, 'a Member leaves'
);
select is((select count(*) from public.aquariums), 2::bigint, 'and no longer reads the Aquarium');
select lives_ok(
  $$select public.leave_aquarium('23000000-0000-0000-0000-000000000001')$$, 'leaving can be replayed'
);
reset role;
delete from public.pro_entitlements where account_id = '13000000-0000-0000-0000-000000000003';
update public.aquariums set is_archived = true where id = '23000000-0000-0000-0000-000000000004';
set local role authenticated;
select is(
  public.preview_aquarium_invitation((select token from links where name = 'first'))->>'status',
  'ready', 'an archived Aquarium does not count in the limit'
);

-- Replacing and revoking.
select pg_temp.act_as(1);
insert into links select 'second', public.create_aquarium_invitation('23000000-0000-0000-0000-000000000001')->>'token';
select throws_ok(
  $$select public.leave_aquarium('23000000-0000-0000-0000-000000000001')$$,
  '42501', 'the owner cannot leave their Aquarium', 'the owner cannot leave'
);
select pg_temp.act_as(4);
insert into public.profiles (account_id, display_name) values ('13000000-0000-0000-0000-000000000004', 'Quatre');
select is(
  public.accept_aquarium_invitation((select token from links where name = 'first'))->>'status',
  'invalid', 'a new link replaces the previous one'
);
select is(
  public.preview_aquarium_invitation((select token from links where name = 'second'))->>'status',
  'ready', 'the new link works'
);
select pg_temp.act_as(1);
select lives_ok(
  $$select public.revoke_aquarium_invitation('23000000-0000-0000-0000-000000000001')$$, 'the owner revokes'
);
select pg_temp.act_as(4);
select is(
  public.accept_aquarium_invitation((select token from links where name = 'second'))->>'status',
  'invalid', 'a revoked link gives no access'
);

-- Expiry.
select pg_temp.act_as(1);
insert into links select 'third', public.create_aquarium_invitation('23000000-0000-0000-0000-000000000001')->>'token';
reset role;
update public.aquarium_invitations set expires_at = now() - interval '1 second';
set local role authenticated;
select pg_temp.act_as(4);
select is(
  public.accept_aquarium_invitation((select token from links where name = 'third')),
  '{"status":"expired"}'::jsonb, 'an expired link says so and reveals nothing else'
);

-- Removing a Member also disables the link they came with.
select pg_temp.act_as(1);
insert into links select 'fourth', public.create_aquarium_invitation('23000000-0000-0000-0000-000000000001')->>'token';
select lives_ok(
  $$select public.remove_aquarium_member('23000000-0000-0000-0000-000000000001', '13000000-0000-0000-0000-000000000002')$$,
  'the owner removes a Member'
);
select lives_ok(
  $$select public.remove_aquarium_member('23000000-0000-0000-0000-000000000001', '13000000-0000-0000-0000-000000000001')$$,
  'removing the owner is ignored'
);
select results_eq(
  $$select account_id::text from public.aquarium_members where aquarium_id = '23000000-0000-0000-0000-000000000001'$$,
  $$values ('13000000-0000-0000-0000-000000000001')$$, 'only the owner is left'
);
select pg_temp.act_as(2);
select is((select count(*) from public.aquariums), 0::bigint, 'the removed Member loses access');
select is(
  public.accept_aquarium_invitation((select token from links where name = 'fourth'))->>'status',
  'invalid', 'and cannot come back with the same link'
);

-- Six participants.
select pg_temp.act_as(1);
insert into links select 'fifth', public.create_aquarium_invitation('23000000-0000-0000-0000-000000000001')->>'token';
reset role;
insert into public.aquarium_members (aquarium_id, account_id, role)
select '23000000-0000-0000-0000-000000000001', ('13000000-0000-0000-0000-00000000000' || n)::uuid, 'member'
from generate_series(3, 7) as n;
set local role authenticated;
select pg_temp.act_as(2);
select is(
  public.accept_aquarium_invitation((select token from links where name = 'fifth'))->>'status',
  'full', 'a seventh participant is refused'
);
select pg_temp.act_as(1);
select is(
  public.create_aquarium_invitation('23000000-0000-0000-0000-000000000001')->>'status',
  'full', 'a full Aquarium cannot invite'
);

-- Archiving.
insert into links select 'bureau', public.create_aquarium_invitation('23000000-0000-0000-0000-000000000002')->>'token';
reset role;
update public.aquariums set is_archived = true where id = '23000000-0000-0000-0000-000000000002';
set local role authenticated;
select is(
  public.create_aquarium_invitation('23000000-0000-0000-0000-000000000002')->>'status',
  'unavailable', 'an archived Aquarium cannot be shared'
);
select pg_temp.act_as(2);
select is(
  public.preview_aquarium_invitation((select token from links where name = 'bureau'))->>'status',
  'invalid', 'the link of an archived Aquarium stops working'
);

reset role;
delete from public.aquariums where id = '23000000-0000-0000-0000-000000000002';
select is(
  (select count(*) from public.aquarium_invitations where aquarium_id = '23000000-0000-0000-0000-000000000002'),
  0::bigint, 'deleting an Aquarium deletes its invitation'
);

select * from finish();
rollback;
