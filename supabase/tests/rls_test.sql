-- Locket Kotlin RLS / trigger / RPC test.
-- Run AFTER 0001_locket_schema.sql. Everything runs inside
-- BEGIN ... ROLLBACK: no rows remain and the first-admin bootstrap
-- is NOT consumed, so this is safe to run against the live project
-- before the owner registers.
-- Verified live 2026-12-28 against ref mthlcoisnwacsefgemwv.

begin;

-- 0. Bootstrap must be available on a fresh project (no accounts).
do $$
begin
    if not public.bootstrap_available() then
        raise exception 'TEST FAILED: bootstrap should be available with zero accounts';
    end if;
end $$;

-- 1. First account ever: no invite needed, becomes main_admin.
insert into auth.users (id, email, raw_user_meta_data)
values ('11111111-1111-1111-1111-111111111111', 'admin@example.test',
        '{"display_name":"مدیر اصلی"}'::jsonb);

do $$
begin
    if not exists (select 1 from public.profiles
                   where id = '11111111-1111-1111-1111-111111111111'
                     and role = 'main_admin' and display_name = 'مدیر اصلی') then
        raise exception 'TEST FAILED: first user must be main_admin with display name';
    end if;
    if public.bootstrap_available() then
        raise exception 'TEST FAILED: bootstrap must close after first account';
    end if;
end $$;

-- 2. Second sign-up without an invite MUST be rejected by the trigger.
do $$
begin
    insert into auth.users (id, email)
    values ('22222222-2222-2222-2222-222222222222', 'member@example.test');
    raise exception 'TEST FAILED: invite-less second user should have been rejected';
exception when others then
    if sqlerrm not like '%invite_required%' then raise; end if;
end $$;

-- 3. Admin (active device session) creates a server-generated invite.
set local role authenticated;
set local "request.jwt.claims" =
  '{"sub":"11111111-1111-1111-1111-111111111111","role":"authenticated","session_id":"aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"}';
select id from public.register_device('Phone A', 'android');

create temp table _invite on commit drop as
    select * from public.create_invite('member@example.test');

do $$
begin
    if (select char_length(plain_code) from _invite) <> 35 then
        raise exception 'TEST FAILED: invite code format';
    end if;
end $$;

-- 4. Wrong code for the invited email MUST be rejected (email alone
--    is not enough); correct code joins as member and consumes it.
reset role;
do $$
begin
    if exists (select 1 from public.invites i, _invite t
               where i.id = t.id and (i.code_hash = t.plain_code
                     or i.code_hash !~ '^[0-9a-f]{64}$')) then
        raise exception 'TEST FAILED: invite code must be stored hashed only';
    end if;
end $$;
do $$
begin
    insert into auth.users (id, email, raw_user_meta_data)
    values ('22222222-2222-2222-2222-222222222222', 'member@example.test',
            '{"invite_token":"00000000-00000000-00000000-00000000"}'::jsonb);
    raise exception 'TEST FAILED: wrong invite code should have been rejected';
exception when others then
    if sqlerrm not like '%invite_required%' then raise; end if;
end $$;

insert into auth.users (id, email, raw_user_meta_data)
select '22222222-2222-2222-2222-222222222222', 'member@example.test',
       jsonb_build_object('invite_token', plain_code, 'display_name', 'عضو')
from _invite;

do $$
begin
    if not exists (select 1 from public.profiles
                   where id = '22222222-2222-2222-2222-222222222222'
                     and role = 'member') then
        raise exception 'TEST FAILED: invited user must join as member';
    end if;
    if exists (select 1 from auth.users
               where id = '22222222-2222-2222-2222-222222222222'
                 and raw_user_meta_data ? 'invite_token') then
        raise exception 'TEST FAILED: invite token must be scrubbed from metadata';
    end if;
    if not exists (select 1 from public.invites
                   where used_by = '22222222-2222-2222-2222-222222222222'
                     and used_at is not null) then
        raise exception 'TEST FAILED: invite must be consumed exactly once';
    end if;
end $$;

-- 5. Member session: register device, write sync record, isolation.
set local role authenticated;
set local "request.jwt.claims" =
  '{"sub":"22222222-2222-2222-2222-222222222222","role":"authenticated","session_id":"bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"}';
select id from public.register_device('Phone B', 'android');

insert into public.sync_records
    (account_id, record_type, record_id, ciphertext, iv, version, updated_at, deleted)
values ('22222222-2222-2222-2222-222222222222', 'note', 'n1', 'Y2lwaGVy', 'aXY=', 2,
        (extract(epoch from now()) * 1000)::bigint, false);

do $$
begin
    if exists (select 1 from public.profiles
               where id = '11111111-1111-1111-1111-111111111111') then
        raise exception 'TEST FAILED: cross-user profile leak';
    end if;
    begin
        update public.profiles set role = 'main_admin'
         where id = '22222222-2222-2222-2222-222222222222';
        raise exception 'TEST FAILED: role update should be denied';
    exception when insufficient_privilege then null;
    end;
    begin
        perform count(*) from public.invites;
        raise exception 'TEST FAILED: invites must not be client-readable';
    exception when insufficient_privilege then null;
    end;
    begin
        perform public.create_invite('x@example.test');
        raise exception 'TEST FAILED: member invite creation should be denied';
    exception when others then
        if sqlerrm not like '%admin_required%' then raise; end if;
    end;
    begin
        insert into public.sync_records
            (account_id, record_type, record_id, ciphertext, iv, version, updated_at)
        values ('22222222-2222-2222-2222-222222222222', 'evil_type', 'n2', 'Y2lwaGVy', 'aXY=', 1,
                (extract(epoch from now()) * 1000)::bigint);
        raise exception 'TEST FAILED: record_type allowlist';
    exception when check_violation then null;
    end;
    begin
        update public.sync_records set version = 1 where record_id = 'n1';
        raise exception 'TEST FAILED: stale version should be rejected';
    exception when others then
        if sqlerrm not like '%STALE_VERSION%' then raise; end if;
    end;
    begin
        update public.sync_records set ciphertext = 'b3RoZXI=' where record_id = 'n1';
        raise exception 'TEST FAILED: same-version rewrite should be rejected';
    exception when others then
        if sqlerrm not like '%sync_record_rollback%' then raise; end if;
    end;
end $$;

-- 6. Fail-closed device revocation (H14).
select public.revoke_device(id) from public.devices
 where account_id = '22222222-2222-2222-2222-222222222222';

do $$
begin
    if exists (select 1 from public.sync_records) then
        raise exception 'TEST FAILED: revoked session must see no sync records';
    end if;
    begin
        insert into public.sync_records
            (account_id, record_type, record_id, ciphertext, iv, version, updated_at)
        values ('22222222-2222-2222-2222-222222222222', 'note', 'n3', 'Y2lwaGVy', 'aXY=', 1,
                (extract(epoch from now()) * 1000)::bigint);
        raise exception 'TEST FAILED: revoked session must not write';
    exception when insufficient_privilege then null;
    end;
    begin
        perform public.register_device('Phone B again', 'android');
        raise exception 'TEST FAILED: revoked session must not re-register';
    exception when others then
        if sqlerrm not like '%DEVICE_REVOKED%' then raise; end if;
    end;
    begin
        perform public.sign_out_everywhere(null);
        raise exception 'TEST FAILED: revoked session must not manage devices';
    exception when others then
        if sqlerrm not like '%DEVICE_REVOKED%' then raise; end if;
    end;
    begin
        update public.devices set revoked_at = null;
        raise exception 'TEST FAILED: direct device update should be denied';
    exception when insufficient_privilege then null;
    end;
end $$;

-- Session with no device row: fail closed.
set local "request.jwt.claims" =
  '{"sub":"22222222-2222-2222-2222-222222222222","role":"authenticated","session_id":"cccccccc-cccc-cccc-cccc-cccccccccccc"}';
do $$
begin
    if exists (select 1 from public.sync_records) then
        raise exception 'TEST FAILED: unregistered session must see no sync records';
    end if;
    if public.device_session_active() then
        raise exception 'TEST FAILED: unregistered session must not be active';
    end if;
end $$;

-- 7. Anon gets nothing except bootstrap_available().
set local role anon;
set local "request.jwt.claims" = '{"role":"anon"}';
do $$
begin
    begin
        perform count(*) from public.profiles;
        raise exception 'TEST FAILED: anon must not read profiles';
    exception when insufficient_privilege then null;
    end;
    begin
        perform count(*) from public.sync_records;
        raise exception 'TEST FAILED: anon must not read sync_records';
    exception when insufficient_privilege then null;
    end;
    if public.bootstrap_available() then
        raise exception 'TEST FAILED: bootstrap must be closed once accounts exist';
    end if;
end $$;

reset role;
select 'ALL RLS TESTS PASSED' as result;

rollback;
