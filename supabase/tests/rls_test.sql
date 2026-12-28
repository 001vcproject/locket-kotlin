-- Locket Supabase RLS & Trigger Smoke Test Script (I03)
-- Run against a disposable local Supabase/Postgres instance after applying 0001_locket_schema.sql.
-- Wrapped in BEGIN ... ROLLBACK so no test rows remain.

begin;

-- Setup two auth users
insert into auth.users (id, email) values
    ('11111111-1111-1111-1111-111111111111', 'admin@example.test'),
    ('22222222-2222-2222-2222-222222222222', 'member@example.test');

-- 1. First user becomes main_admin without invite
set local role authenticated;
set local "request.jwt.claims" = '{"sub":"11111111-1111-1111-1111-111111111111","role":"authenticated"}';
select public.register_locket_profile('مدیر اصلی', null);

do $$
begin
    if not exists (
        select 1 from public.profiles
        where id = '11111111-1111-1111-1111-111111111111' and role = 'main_admin'
    ) then
        raise exception 'TEST FAILED: first user must be main_admin';
    end if;
end $$;

-- 2. Admin registers a device and issues an invite
select id as admin_device_id from public.register_device('Phone A', 'android');
insert into public.invites (code_hash, invited_email, created_by, expires_at)
values ('hash_valid_30d', 'member@example.test', '11111111-1111-1111-1111-111111111111', ((extract(epoch from now()) + 86400) * 1000)::bigint);

-- 3. Second user without invite MUST fail
set local "request.jwt.claims" = '{"sub":"22222222-2222-2222-2222-222222222222","role":"authenticated"}';
do $$
begin
    perform public.register_locket_profile('کاربر بدون دعوت', null);
    raise exception 'TEST FAILED: invite-less second user should have been rejected';
exception when others then
    if sqlerrm not like '%INVITE_REQUIRED%' then raise; end if;
end $$;

-- 4. Second user with valid invite succeeds as member
select public.register_locket_profile('عضو دعوت‌شده', 'hash_valid_30d');

-- 5. Cross-user isolation: member cannot see admin's sync records
do $$
begin
    if exists (select 1 from public.profiles where id = '11111111-1111-1111-1111-111111111111') then
        raise exception 'TEST FAILED: cross-user profile leak';
    end if;
end $$;

-- 6. Direct device UPDATE (trying to un-revoke) MUST fail under RLS (no update policy exists)
do $$
declare v_rows int;
begin
    update public.devices set revoked_at = null where account_id = '22222222-2222-2222-2222-222222222222';
    get diagnostics v_rows = row_count;
    if v_rows <> 0 then
        raise exception 'TEST FAILED: direct device update should be blocked by RLS';
    end if;
end $$;

-- 7. Monotonic version & tombstone resurrection guard
insert into public.sync_records (account_id, record_type, record_id, ciphertext, iv, version, updated_at, deleted)
values ('22222222-2222-2222-2222-222222222222', 'note', 'n1', 'ct1', 'iv1', 2, 1000, true);

do $$
begin
    update public.sync_records set version = 1 where record_id = 'n1';
    raise exception 'TEST FAILED: stale version update should be rejected';
exception when others then
    if sqlerrm not like '%STALE_VERSION%' then raise; end if;
end $$;

do $$
begin
    update public.sync_records set deleted = false, updated_at = 2000 where record_id = 'n1';
    raise exception 'TEST FAILED: tombstone resurrection should be rejected';
exception when others then
    if sqlerrm not like '%TOMBSTONE_RESURRECTION_REJECTED%' then raise; end if;
end $$;

rollback;
