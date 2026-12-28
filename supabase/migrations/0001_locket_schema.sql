-- Locket Kotlin backend schema (PostgreSQL / Supabase).
--
-- APPLIED 2026-12-28 to the dedicated "Locket Kotlin" project
-- (ref mthlcoisnwacsefgemwv, eu-central-1). This is a SEPARATE project
-- from the Flutter Locket project; never apply this file there.
-- The script is idempotent: re-running it re-asserts the final state.
--
-- Security model (adapted from the audited Flutter Locket migrations):
--   1. Mandatory account. The FIRST account ever becomes main_admin
--      with no invite (bootstrap, serialized by an advisory lock in
--      the auth.users trigger). Every later sign-up needs a valid,
--      unexpired, single-use, email-bound invite CODE whose SHA-256
--      hash matches; knowing the invited email is not enough.
--      Enforced in two layers: the GoTrue before_user_created hook
--      (clean 403 invite_required) and a BEFORE INSERT trigger on
--      auth.users (atomic backstop if hook config is ever lost).
--   2. Invites are generated server-side by create_invite() (128-bit
--      code, shown once); only the hash is stored. Clients have NO
--      direct grant on invites at all.
--   3. Devices are bound to the caller's GoTrue session_id claim.
--      sync_records / key_wraps RLS requires an active (non-revoked)
--      device row for the caller's session — fail closed: no device
--      row, a revoked row, or a forged header all get nothing.
--      Revocation is irreversible; device mutations go only through
--      SECURITY DEFINER RPCs that re-check the caller's session.
--   4. Ciphertext only: sync_records holds device-encrypted payloads.
--      No plaintext, OTP, raw SMS, full account numbers, PINs or
--      master keys ever reach this schema.
--   5. Anti-rollback monotonic versions, tombstones, record-type
--      allowlist, payload-size bounds, per-user quotas (insert AND
--      update), key-wrap history archive (service-role only).
--   6. Every function pins search_path = '' and fully qualifies
--      names; grants are explicit and minimal; anon gets nothing
--      except bootstrap_available() (so the app can show the
--      first-admin registration form vs. the invite form).
--
-- Email confirmation is OFF in the auth config (mailer_autoconfirm)
-- because no custom SMTP is configured yet and Supabase's built-in
-- mailer only delivers to project-team addresses. Registration is
-- still gated by bootstrap + invite codes; the trade-off is that
-- email ownership is unverified and password-reset mail cannot
-- reach real users until custom SMTP is set up.

create extension if not exists "pgcrypto" with schema extensions;

-- ===========================================================================
-- Tables
-- ===========================================================================

create table if not exists public.profiles (
    id uuid primary key references auth.users(id) on delete cascade,
    email text not null unique
        check (email = lower(btrim(email))
               and email ~ '^[^@[:space:]]+@[^@[:space:]]+\.[^@[:space:]]+$'),
    display_name text not null check (char_length(display_name) between 1 and 80),
    avatar_initial text not null check (char_length(avatar_initial) between 1 and 2),
    role text not null default 'member' check (role in ('main_admin', 'member')),
    created_at bigint not null default (extract(epoch from now()) * 1000)::bigint,
    updated_at bigint not null default (extract(epoch from now()) * 1000)::bigint
);

-- At most one main_admin can ever exist.
create unique index if not exists profiles_single_main_admin_idx
    on public.profiles ((1)) where role = 'main_admin';

create table if not exists public.invites (
    id uuid primary key default gen_random_uuid(),
    code_hash text not null unique check (code_hash ~ '^[0-9a-f]{64}$'),
    invited_email text not null
        check (invited_email = lower(btrim(invited_email))
               and invited_email ~ '^[^@[:space:]]+@[^@[:space:]]+\.[^@[:space:]]+$'),
    created_by uuid references public.profiles(id) on delete set null,
    expires_at bigint not null,
    used_by uuid references auth.users(id) on delete set null,
    used_at bigint,
    revoked_at bigint,
    created_at bigint not null default (extract(epoch from now()) * 1000)::bigint
);

-- used_by must reference auth.users, not profiles: the sign-up
-- trigger consumes the invite before creating the profile row.
do $$
begin
    if exists (select 1 from pg_constraint
               where conname = 'invites_used_by_fkey'
                 and conrelid = 'public.invites'::regclass
                 and confrelid = 'public.profiles'::regclass) then
        alter table public.invites drop constraint invites_used_by_fkey;
        alter table public.invites add constraint invites_used_by_fkey
            foreign key (used_by) references auth.users(id) on delete set null;
    end if;
end;
$$;

-- At most one open (unused, unrevoked) invite per email; re-issuing
-- rotates the code via create_invite().
create unique index if not exists invites_one_open_per_email_idx
    on public.invites (lower(invited_email))
    where used_at is null and revoked_at is null;

create table if not exists public.key_wraps (
    account_id uuid primary key references public.profiles(id) on delete cascade,
    password_wrapped_dek text not null check (char_length(password_wrapped_dek) between 40 and 8192),
    password_kdf_salt text not null check (char_length(password_kdf_salt) between 16 and 512),
    password_kdf_iterations integer not null check (password_kdf_iterations between 10000 and 5000000),
    password_wrap_iv text not null default '' check (char_length(password_wrap_iv) <= 512),
    recovery_wrapped_dek text not null check (char_length(recovery_wrapped_dek) between 40 and 8192),
    recovery_kdf_salt text not null check (char_length(recovery_kdf_salt) between 16 and 512),
    recovery_kdf_iterations integer not null check (recovery_kdf_iterations between 10000 and 5000000),
    recovery_wrap_iv text not null default '' check (char_length(recovery_wrap_iv) <= 512),
    key_version integer not null default 1 check (key_version >= 1),
    updated_at bigint not null default (extract(epoch from now()) * 1000)::bigint
);

-- Every key-wrap overwrite archives the old row where only the
-- service role can read it, so a hijacked session cannot make the
-- data key unrecoverable.
create table if not exists public.key_wrap_history (
    id bigint generated always as identity primary key,
    account_id uuid not null,
    password_wrapped_dek text not null,
    password_kdf_salt text not null,
    password_kdf_iterations integer not null,
    password_wrap_iv text not null default '',
    recovery_wrapped_dek text not null,
    recovery_kdf_salt text not null,
    recovery_kdf_iterations integer not null,
    recovery_wrap_iv text not null default '',
    key_version integer not null,
    archived_at timestamptz not null default now()
);

create table if not exists public.devices (
    id uuid primary key default gen_random_uuid(),
    account_id uuid not null references public.profiles(id) on delete cascade,
    session_id uuid,
    device_name text not null check (char_length(device_name) between 1 and 80),
    platform text not null default 'android' check (platform in ('android', 'windows', 'other')),
    last_seen_at bigint not null default (extract(epoch from now()) * 1000)::bigint,
    revoked_at bigint,
    created_at bigint not null default (extract(epoch from now()) * 1000)::bigint
);

create index if not exists idx_devices_account on public.devices (account_id);
-- One device row per (account, GoTrue session): a revoked session can
-- never register a second row to resurrect itself.
create unique index if not exists devices_account_session_idx
    on public.devices (account_id, session_id) where session_id is not null;

create sequence if not exists public.sync_records_seq start 1;

create table if not exists public.sync_records (
    account_id uuid not null references public.profiles(id) on delete cascade,
    record_type text not null check (record_type in (
        'bank_sender', 'bank_account', 'bank_transaction', 'tx_category',
        'note', 'reminder', 'debt', 'debt_payment', 'vault_item'
    )),
    record_id text not null check (char_length(record_id) between 1 and 200),
    ciphertext text not null check (char_length(ciphertext) between 1 and 5600000),
    iv text not null check (char_length(iv) between 1 and 512),
    version bigint not null default 1 check (version between 1 and 1000000000),
    updated_at bigint not null,
    deleted boolean not null default false,
    origin_device_id uuid references public.devices(id) on delete set null,
    -- Assigned by the guard trigger (security definer); the 0 default
    -- is never visible and avoids granting the sequence to clients.
    server_seq bigint not null default 0,
    primary key (account_id, record_type, record_id)
);

alter table public.sync_records alter column server_seq set default 0;

create index if not exists idx_sync_records_seq_pull
    on public.sync_records (account_id, server_seq);

-- ===========================================================================
-- Helpers (all search_path-pinned, fully qualified)
-- ===========================================================================

-- Normalize a presented invite code (case-insensitive, separators
-- ignored) and hash it. Only the hash is ever stored.
create or replace function public.invite_code_hash(candidate text)
returns text language sql immutable set search_path = '' as $$
    select case when candidate is null then null
        else encode(sha256(convert_to(
            upper(regexp_replace(candidate, '[^A-Za-z0-9]', '', 'g')), 'UTF8')), 'hex')
    end;
$$;
revoke all on function public.invite_code_hash(text) from public, anon, authenticated;

create or replace function public.has_open_invite(candidate_email text, candidate_code text)
returns boolean language sql stable security definer set search_path = '' as $$
    select candidate_email is not null and candidate_code is not null and exists (
        select 1 from public.invites
        where lower(invited_email) = lower(candidate_email)
          and code_hash = public.invite_code_hash(candidate_code)
          and used_at is null
          and revoked_at is null
          and expires_at > (extract(epoch from now()) * 1000)::bigint
    );
$$;
revoke all on function public.has_open_invite(text, text) from public, anon, authenticated;

-- First-admin bootstrap is available only while NO auth user and NO
-- profile exists. If either exists (even a deleted-user orphan
-- profile), bootstrap stays closed forever: fail closed.
create or replace function public.no_accounts_yet()
returns boolean language sql stable security definer set search_path = '' as $$
    select not exists (select 1 from auth.users)
       and not exists (select 1 from public.profiles);
$$;
revoke all on function public.no_accounts_yet() from public, anon, authenticated;

-- The one anon-callable RPC: lets the app choose between the
-- first-admin registration form and the invite-only form. Reveals
-- only whether any account exists yet.
create or replace function public.bootstrap_available()
returns boolean language sql stable security definer set search_path = '' as $$
    select public.no_accounts_yet();
$$;
revoke all on function public.bootstrap_available() from public;
grant execute on function public.bootstrap_available() to anon, authenticated;

create or replace function public.is_main_admin(uid uuid)
returns boolean language sql stable security definer set search_path = '' as $$
    select exists (select 1 from public.profiles where id = uid and role = 'main_admin');
$$;
revoke all on function public.is_main_admin(uuid) from public, anon, authenticated;

-- The caller's GoTrue session id from the access-token claims.
-- Null for tokens without the claim (they then match no device).
create or replace function public.current_session_id()
returns uuid language plpgsql stable set search_path = '' as $$
begin
    return nullif(auth.jwt() ->> 'session_id', '')::uuid;
exception when others then
    return null;
end;
$$;
revoke all on function public.current_session_id() from public, anon;
grant execute on function public.current_session_id() to authenticated;

-- H14 fail-closed: true ONLY when the caller's own session has a
-- registered, non-revoked device row. No header trust, no fallback.
-- SECURITY DEFINER is load-bearing: the devices SELECT policy calls
-- this, so invoker rights would recurse through that policy.
create or replace function public.device_session_active()
returns boolean language sql stable security definer set search_path = '' as $$
    select exists (
        select 1 from public.devices d
        where d.account_id = (select auth.uid())
          and d.session_id is not null
          and d.session_id = public.current_session_id()
          and d.revoked_at is null
    );
$$;
revoke all on function public.device_session_active() from public, anon;
grant execute on function public.device_session_active() to authenticated;

-- ===========================================================================
-- Sign-up gate: hook (layer 1) + auth.users triggers (layer 2)
-- ===========================================================================

create or replace function public.before_user_created_hook(event jsonb)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
    candidate_email text := event -> 'user' ->> 'email';
    candidate_code text := event -> 'user' -> 'user_metadata' ->> 'invite_token';
begin
    if public.no_accounts_yet()
       or public.has_open_invite(candidate_email, candidate_code) then
        return '{}'::jsonb;
    end if;
    return jsonb_build_object('error', jsonb_build_object(
        'http_code', 403, 'message', 'invite_required'));
end;
$$;
revoke all on function public.before_user_created_hook(jsonb) from public, anon, authenticated;
grant execute on function public.before_user_created_hook(jsonb) to supabase_auth_admin;
grant usage on schema public to supabase_auth_admin;
grant select on public.invites to supabase_auth_admin;
grant select on public.profiles to supabase_auth_admin;

-- Atomic gate: the advisory lock serializes concurrent first
-- registrations, so exactly one commits as main_admin and the loser
-- then sees an account exists and is rejected without an invite.
create or replace function public.enforce_invite_only_signup()
returns trigger language plpgsql security definer set search_path = '' as $$
begin
    perform pg_advisory_xact_lock(hashtextextended('locket_kotlin_admin_bootstrap', 0));
    if public.no_accounts_yet() then
        return new;  -- bootstrap: first account ever, no invite needed
    end if;
    if not public.has_open_invite(new.email, new.raw_user_meta_data ->> 'invite_token') then
        raise exception 'invite_required' using errcode = 'P0001';
    end if;
    return new;
end;
$$;
revoke all on function public.enforce_invite_only_signup() from public, anon, authenticated;

drop trigger if exists locket_invite_only_signup on auth.users;
create trigger locket_invite_only_signup
    before insert on auth.users
    for each row execute function public.enforce_invite_only_signup();

-- After insert: consume the invite (asserted for everyone except the
-- bootstrap account), create the profile (main_admin iff this is the
-- only account, which under the advisory lock means the first ever),
-- and scrub the invite token out of stored user metadata.
-- display_name comes from sign-up metadata, sanitized and bounded;
-- it is a routing/display label only, never synced content.
create or replace function public.after_auth_user_created()
returns trigger language plpgsql security definer set search_path = '' as $$
declare
    consumed integer;
    account_count bigint;
    v_now bigint := (extract(epoch from now()) * 1000)::bigint;
    v_name text := left(btrim(coalesce(new.raw_user_meta_data ->> 'display_name', '')), 80);
begin
    update public.invites
       set used_at = v_now, used_by = new.id
     where lower(invited_email) = lower(new.email)
       and code_hash = public.invite_code_hash(new.raw_user_meta_data ->> 'invite_token')
       and used_at is null
       and revoked_at is null
       and expires_at > v_now;
    get diagnostics consumed = row_count;

    select count(*) into account_count from auth.users;

    if consumed <> 1 and account_count > 1 then
        raise exception 'invite_required' using errcode = 'P0001';
    end if;

    if v_name = '' then
        v_name := left(split_part(lower(new.email), '@', 1), 80);
    end if;

    insert into public.profiles
        (id, email, display_name, avatar_initial, role, created_at, updated_at)
    values (new.id, lower(new.email), v_name, left(v_name, 1),
            case when account_count = 1 then 'main_admin' else 'member' end,
            v_now, v_now)
    on conflict (id) do nothing;

    if new.raw_user_meta_data ? 'invite_token' then
        update auth.users
           set raw_user_meta_data = raw_user_meta_data - 'invite_token'
         where id = new.id;
    end if;
    return new;
end;
$$;
revoke all on function public.after_auth_user_created() from public, anon, authenticated;

drop trigger if exists locket_after_auth_user_created on auth.users;
create trigger locket_after_auth_user_created
    after insert on auth.users
    for each row execute function public.after_auth_user_created();

-- ===========================================================================
-- Guards: profile columns, device rows, sync records, key-wrap archive
-- ===========================================================================

-- Clients may only ever change display_name / avatar_initial (also
-- enforced by column grants below); role/email/id are immutable and
-- role is never client-assignable.
create or replace function public.guard_profile_columns()
returns trigger language plpgsql set search_path = '' as $$
begin
    if current_user in ('anon', 'authenticated') then
        if tg_op = 'INSERT' then
            raise exception 'profile_not_client_creatable' using errcode = '42501';
        end if;
        if new.id <> old.id or new.email <> old.email or new.role <> old.role
           or new.created_at <> old.created_at then
            raise exception 'profile_immutable' using errcode = '42501';
        end if;
    end if;
    if tg_op = 'UPDATE' then
        new.updated_at := (extract(epoch from now()) * 1000)::bigint;
    end if;
    return new;
end;
$$;
revoke all on function public.guard_profile_columns() from public, anon, authenticated;

drop trigger if exists profiles_guard on public.profiles;
create trigger profiles_guard
    before insert or update on public.profiles
    for each row execute function public.guard_profile_columns();

-- A revoked device row is frozen forever; identity columns immutable.
create or replace function public.guard_device_row()
returns trigger language plpgsql set search_path = '' as $$
begin
    if old.revoked_at is not null then
        raise exception 'device_revoked' using errcode = '42501';
    end if;
    if new.id <> old.id or new.account_id <> old.account_id
       or new.session_id is distinct from old.session_id
       or new.platform <> old.platform
       or new.created_at <> old.created_at then
        raise exception 'device_immutable' using errcode = '42501';
    end if;
    return new;
end;
$$;
revoke all on function public.guard_device_row() from public, anon, authenticated;

drop trigger if exists devices_guard on public.devices;
create trigger devices_guard
    before update on public.devices
    for each row execute function public.guard_device_row();

-- Monotonic versions + anti-rollback + tombstone protection +
-- server-assigned sequence + plausible client stamps. An exact
-- idempotent rewrite (same version/ciphertext/iv/deleted/stamp) is
-- allowed so outbox retries converge; anything else at the same or
-- lower version is rejected and reconciles on the next pull.
-- SECURITY DEFINER so nextval() works without granting the sequence
-- to clients; the function reads no tables and only validates/assigns.
create or replace function public.guard_sync_record()
returns trigger language plpgsql security definer set search_path = '' as $$
declare
    v_now bigint := (extract(epoch from now()) * 1000)::bigint;
begin
    if new.updated_at < 946684800000 or new.updated_at > v_now + 86400000 then
        raise exception 'sync_record_stamp' using errcode = '22023';
    end if;
    if tg_op = 'UPDATE' then
        if new.account_id <> old.account_id
           or new.record_type <> old.record_type
           or new.record_id <> old.record_id then
            raise exception 'sync_record_immutable' using errcode = '42501';
        end if;
        if new.version < old.version then
            raise exception 'STALE_VERSION' using errcode = '42501';
        end if;
        if new.version = old.version and (
               new.ciphertext is distinct from old.ciphertext
               or new.iv is distinct from old.iv
               or new.deleted is distinct from old.deleted
               or new.updated_at is distinct from old.updated_at) then
            raise exception 'sync_record_rollback' using errcode = '42501';
        end if;
    end if;
    new.server_seq := nextval('public.sync_records_seq');
    return new;
end;
$$;
revoke all on function public.guard_sync_record() from public, anon, authenticated;

drop trigger if exists sync_records_guard on public.sync_records;
create trigger sync_records_guard
    before insert or update on public.sync_records
    for each row execute function public.guard_sync_record();

create or replace function public.archive_key_wrap()
returns trigger language plpgsql security definer set search_path = '' as $$
begin
    insert into public.key_wrap_history
        (account_id, password_wrapped_dek, password_kdf_salt,
         password_kdf_iterations, password_wrap_iv, recovery_wrapped_dek,
         recovery_kdf_salt, recovery_kdf_iterations, recovery_wrap_iv,
         key_version)
    values (old.account_id, old.password_wrapped_dek, old.password_kdf_salt,
            old.password_kdf_iterations, old.password_wrap_iv,
            old.recovery_wrapped_dek, old.recovery_kdf_salt,
            old.recovery_kdf_iterations, old.recovery_wrap_iv,
            old.key_version);
    if tg_op = 'DELETE' then
        return old;
    end if;
    new.updated_at := (extract(epoch from now()) * 1000)::bigint;
    return new;
end;
$$;
revoke all on function public.archive_key_wrap() from public, anon, authenticated;

drop trigger if exists key_wraps_archive on public.key_wraps;
create trigger key_wraps_archive
    before update or delete on public.key_wraps
    for each row execute function public.archive_key_wrap();

-- Per-user quotas on insert AND update (statement-level, so a batch
-- upsert pays the scan once; raising rolls the whole batch back).
create or replace function public.enforce_sync_quota()
returns trigger language plpgsql security definer set search_path = '' as $$
declare
    target uuid;
    rows_now bigint;
    bytes_now bigint;
begin
    for target in select distinct account_id from new_rows loop
        select count(*), coalesce(sum(char_length(ciphertext)), 0)
          into rows_now, bytes_now
          from public.sync_records where account_id = target;
        if rows_now > 500000 or bytes_now > 536870912 then
            raise exception 'sync_quota_exceeded' using errcode = '54000';
        end if;
    end loop;
    return null;
end;
$$;
revoke all on function public.enforce_sync_quota() from public, anon, authenticated;

drop trigger if exists sync_records_quota on public.sync_records;
create trigger sync_records_quota
    after insert on public.sync_records
    referencing new table as new_rows
    for each statement execute function public.enforce_sync_quota();

drop trigger if exists sync_records_quota_update on public.sync_records;
create trigger sync_records_quota_update
    after update on public.sync_records
    referencing new table as new_rows
    for each statement execute function public.enforce_sync_quota();

-- ===========================================================================
-- Admin invite RPCs (server-generated codes, hash-only storage)
-- ===========================================================================

create or replace function public.create_invite(p_invited_email text)
returns table (id uuid, invited_email text, plain_code text, expires_at bigint, created_at bigint)
language plpgsql security definer set search_path = '' as $$
declare
    v_email text := lower(btrim(coalesce(p_invited_email, '')));
    v_hex text;
    v_code text;
    v_now bigint := (extract(epoch from now()) * 1000)::bigint;
    v_expires bigint := v_now + 2592000000;  -- 30 days
    v_id uuid;
begin
    if auth.uid() is null or not public.is_main_admin(auth.uid()) then
        raise exception 'admin_required' using errcode = '42501';
    end if;
    if not public.device_session_active() then
        raise exception 'DEVICE_REVOKED' using errcode = '42501';
    end if;
    if v_email !~ '^[^@[:space:]]+@[^@[:space:]]+\.[^@[:space:]]+$' then
        raise exception 'invalid_email' using errcode = '22023';
    end if;
    if exists (select 1 from auth.users u where lower(u.email) = v_email) then
        raise exception 'already_registered' using errcode = '23505';
    end if;

    v_hex := upper(encode(extensions.gen_random_bytes(16), 'hex'));
    v_code := substr(v_hex, 1, 8) || '-' || substr(v_hex, 9, 8)
           || '-' || substr(v_hex, 17, 8) || '-' || substr(v_hex, 25, 8);

    -- Re-issuing rotates the code: revoke any open invite first.
    update public.invites set revoked_at = v_now
     where lower(invites.invited_email) = v_email
       and used_at is null and revoked_at is null;

    insert into public.invites
        (code_hash, invited_email, created_by, expires_at, created_at)
    values (public.invite_code_hash(v_code), v_email, auth.uid(), v_expires, v_now)
    returning invites.id into v_id;

    return query select v_id, v_email, v_code, v_expires, v_now;
end;
$$;
revoke all on function public.create_invite(text) from public, anon;
grant execute on function public.create_invite(text) to authenticated;

-- Admin-only invite list (never the hash).
create or replace function public.list_invites()
returns table (id uuid, invited_email text, expires_at bigint,
               used_by uuid, used_at bigint, revoked_at bigint, created_at bigint)
language plpgsql stable security definer set search_path = '' as $$
begin
    if auth.uid() is null or not public.is_main_admin(auth.uid()) then
        raise exception 'admin_required' using errcode = '42501';
    end if;
    return query
        select i.id, i.invited_email, i.expires_at, i.used_by,
               i.used_at, i.revoked_at, i.created_at
          from public.invites i
         order by i.created_at desc;
end;
$$;
revoke all on function public.list_invites() from public, anon;
grant execute on function public.list_invites() to authenticated;

create or replace function public.revoke_invite(p_invite_id uuid)
returns void language plpgsql security definer set search_path = '' as $$
begin
    if auth.uid() is null or not public.is_main_admin(auth.uid()) then
        raise exception 'admin_required' using errcode = '42501';
    end if;
    if not public.device_session_active() then
        raise exception 'DEVICE_REVOKED' using errcode = '42501';
    end if;
    update public.invites
       set revoked_at = (extract(epoch from now()) * 1000)::bigint
     where id = p_invite_id and used_at is null and revoked_at is null;
end;
$$;
revoke all on function public.revoke_invite(uuid) from public, anon;
grant execute on function public.revoke_invite(uuid) to authenticated;

-- ===========================================================================
-- Device RPCs (session-bound, fail-closed)
-- ===========================================================================

-- Registers the caller's CURRENT GoTrue session as a device.
-- Idempotent for the same session (returns the existing row), but a
-- revoked session can never re-register: it must sign in again,
-- which creates a new session. Also prunes long-revoked rows and
-- caps total rows so repeated sign-ins cannot lock the owner out.
create or replace function public.register_device(p_device_name text, p_platform text default 'android')
returns public.devices language plpgsql security definer set search_path = '' as $$
declare
    v_uid uuid := auth.uid();
    v_session uuid := public.current_session_id();
    v_now bigint := (extract(epoch from now()) * 1000)::bigint;
    v_dev public.devices%rowtype;
    v_count bigint;
begin
    if v_uid is null then raise exception 'AUTH_REQUIRED' using errcode = '42501'; end if;
    if v_session is null then raise exception 'SESSION_REQUIRED' using errcode = '42501'; end if;
    if not exists (select 1 from public.profiles where id = v_uid) then
        raise exception 'PROFILE_NOT_FOUND' using errcode = '42501';
    end if;

    select * into v_dev from public.devices
     where account_id = v_uid and session_id = v_session;
    if found then
        if v_dev.revoked_at is not null then
            raise exception 'DEVICE_REVOKED' using errcode = '42501';
        end if;
        update public.devices set last_seen_at = v_now where id = v_dev.id
        returning * into v_dev;
        return v_dev;
    end if;

    delete from public.devices
     where account_id = v_uid and revoked_at is not null
       and revoked_at < v_now - 7776000000;  -- 90 days
    select count(*) into v_count from public.devices where account_id = v_uid;
    if v_count >= 100 then
        raise exception 'device_quota_exceeded' using errcode = '54000';
    end if;

    insert into public.devices
        (account_id, session_id, device_name, platform, last_seen_at, created_at)
    values (v_uid, v_session,
            left(btrim(coalesce(nullif(btrim(p_device_name), ''), 'Android')), 80),
            case when p_platform in ('android', 'windows', 'other')
                 then p_platform else 'android' end,
            v_now, v_now)
    returning * into v_dev;
    return v_dev;
end;
$$;
revoke all on function public.register_device(text, text) from public, anon;
grant execute on function public.register_device(text, text) to authenticated;

create or replace function public.rename_device(p_device_id uuid, p_new_name text)
returns void language plpgsql security definer set search_path = '' as $$
begin
    if auth.uid() is null then raise exception 'AUTH_REQUIRED' using errcode = '42501'; end if;
    if not public.device_session_active() then
        raise exception 'DEVICE_REVOKED' using errcode = '42501';
    end if;
    update public.devices
       set device_name = left(btrim(p_new_name), 80)
     where id = p_device_id and account_id = auth.uid() and revoked_at is null
       and btrim(coalesce(p_new_name, '')) <> '';
end;
$$;
revoke all on function public.rename_device(uuid, text) from public, anon;
grant execute on function public.rename_device(uuid, text) to authenticated;

-- Irreversible: only sets revoked_at while it is still NULL.
create or replace function public.revoke_device(p_device_id uuid)
returns void language plpgsql security definer set search_path = '' as $$
begin
    if auth.uid() is null then raise exception 'AUTH_REQUIRED' using errcode = '42501'; end if;
    if not public.device_session_active() then
        raise exception 'DEVICE_REVOKED' using errcode = '42501';
    end if;
    update public.devices
       set revoked_at = (extract(epoch from now()) * 1000)::bigint
     where id = p_device_id and account_id = auth.uid() and revoked_at is null;
end;
$$;
revoke all on function public.revoke_device(uuid) from public, anon;
grant execute on function public.revoke_device(uuid) to authenticated;

create or replace function public.sign_out_everywhere(p_keep_device_id uuid default null)
returns void language plpgsql security definer set search_path = '' as $$
begin
    if auth.uid() is null then raise exception 'AUTH_REQUIRED' using errcode = '42501'; end if;
    if not public.device_session_active() then
        raise exception 'DEVICE_REVOKED' using errcode = '42501';
    end if;
    update public.devices
       set revoked_at = (extract(epoch from now()) * 1000)::bigint
     where account_id = auth.uid()
       and (p_keep_device_id is null or id <> p_keep_device_id)
       and revoked_at is null;
end;
$$;
revoke all on function public.sign_out_everywhere(uuid) from public, anon;
grant execute on function public.sign_out_everywhere(uuid) to authenticated;

-- Drop the old header-trusting helper and profile RPC if a previous
-- draft of this schema was ever applied.
drop function if exists public.caller_device_is_active(uuid);
drop function if exists public.register_locket_profile(text, text);

-- ===========================================================================
-- RLS + explicit grants (deny by default; anon gets nothing)
-- ===========================================================================

alter table public.profiles enable row level security;
alter table public.invites enable row level security;
alter table public.key_wraps enable row level security;
alter table public.key_wrap_history enable row level security;
alter table public.devices enable row level security;
alter table public.sync_records enable row level security;

revoke all on public.profiles, public.invites, public.key_wraps,
    public.key_wrap_history, public.devices, public.sync_records
    from public, anon, authenticated;
revoke all on sequence public.sync_records_seq from public, anon, authenticated;

-- Profiles: read own row; update ONLY display columns (column grant
-- + guard trigger + RLS). No insert/delete: trigger-created.
grant select on public.profiles to authenticated;
grant update (display_name, avatar_initial) on public.profiles to authenticated;

drop policy if exists profiles_select_own on public.profiles;
create policy profiles_select_own on public.profiles
    for select to authenticated using (id = (select auth.uid()));
drop policy if exists profiles_update_own on public.profiles;
create policy profiles_update_own on public.profiles
    for update to authenticated
    using (id = (select auth.uid()))
    with check (id = (select auth.uid()));

-- Invites: no client grant and no policy at all (RPCs only).
drop policy if exists invites_admin_select on public.invites;
drop policy if exists invites_admin_insert on public.invites;
drop policy if exists invites_admin_update on public.invites;

-- Key wraps: own row + active device session. No delete.
grant select, insert, update on public.key_wraps to authenticated;
drop policy if exists key_wraps_own_all on public.key_wraps;
create policy key_wraps_own_all on public.key_wraps
    for all to authenticated
    using (account_id = (select auth.uid())
           and (select public.device_session_active()))
    with check (account_id = (select auth.uid())
           and (select public.device_session_active()));

-- Key-wrap history: service role only (no grant, no policy).

-- Devices: SELECT only for clients (mutations via RPCs). An active
-- session sees all of the owner's devices; a revoked/unregistered
-- session sees only its own row so the app can detect revocation.
grant select on public.devices to authenticated;
drop policy if exists devices_own_select on public.devices;
create policy devices_own_select on public.devices
    for select to authenticated
    using (account_id = (select auth.uid())
           and ((select public.device_session_active())
                or session_id = public.current_session_id()));

-- Sync records: own rows + active device session. No delete
-- (tombstones are the deletion path).
grant select, insert, update on public.sync_records to authenticated;
drop policy if exists sync_records_own_select on public.sync_records;
create policy sync_records_own_select on public.sync_records
    for select to authenticated
    using (account_id = (select auth.uid())
           and (select public.device_session_active()));
drop policy if exists sync_records_own_insert on public.sync_records;
create policy sync_records_own_insert on public.sync_records
    for insert to authenticated
    with check (account_id = (select auth.uid())
           and (select public.device_session_active()));
drop policy if exists sync_records_own_update on public.sync_records;
create policy sync_records_own_update on public.sync_records
    for update to authenticated
    using (account_id = (select auth.uid())
           and (select public.device_session_active()))
    with check (account_id = (select auth.uid())
           and (select public.device_session_active()));

-- Future tables/functions in public start closed for clients.
alter default privileges in schema public
    revoke all on tables from anon, authenticated;
alter default privileges in schema public
    revoke execute on functions from public, anon, authenticated;

-- Realtime for foreground sync (RLS still applies to subscribers).
do $$
begin
    if not exists (select 1 from pg_publication_tables
                   where pubname = 'supabase_realtime'
                     and schemaname = 'public' and tablename = 'sync_records') then
        alter publication supabase_realtime add table public.sync_records;
    end if;
    if not exists (select 1 from pg_publication_tables
                   where pubname = 'supabase_realtime'
                     and schemaname = 'public' and tablename = 'devices') then
        alter publication supabase_realtime add table public.devices;
    end if;
end;
$$;
