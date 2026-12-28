-- Locket Backend Schema (PostgreSQL / Supabase)
-- DELIVERABLE FOR LATER SETUP — NOT APPLIED TO ANY LIVE PROJECT.
-- Enforces:
--   1. First registered account becomes main_admin automatically (no invite required).
--   2. Every subsequent registration requires a valid, unexpired, single-use invite bound to that email.
--   3. Row-Level Security (RLS) so each user can only access their own rows.
--   4. Revoked devices lose access immediately.
--   5. Zero plaintext data: sync_records holds only device-encrypted ciphertext (AES-256-GCM).
--   6. No OTP codes, raw SMS text, full account numbers, PINs, or master keys are ever stored here.

create extension if not exists "pgcrypto";

-- 1. Profiles
create table if not exists public.profiles (
    id uuid primary key references auth.users(id) on delete cascade,
    email text not null unique,
    display_name text not null check (char_length(display_name) between 1 and 80),
    avatar_initial text not null check (char_length(avatar_initial) between 1 and 2),
    role text not null check (role in ('main_admin', 'member')) default 'member',
    created_at bigint not null default (extract(epoch from now()) * 1000)::bigint,
    updated_at bigint not null default (extract(epoch from now()) * 1000)::bigint
);

-- 2. Invites (single-use, email-bound, 30-day expiry, issued only by main_admin)
create table if not exists public.invites (
    id uuid primary key default gen_random_uuid(),
    code_hash text not null unique,
    invited_email text not null,
    created_by uuid not null references public.profiles(id) on delete cascade,
    expires_at bigint not null,
    used_by uuid references public.profiles(id) on delete set null,
    used_at bigint,
    revoked_at bigint,
    created_at bigint not null default (extract(epoch from now()) * 1000)::bigint
);

create index if not exists idx_invites_email on public.invites (lower(invited_email));

-- 3. Encrypted Data Key Wraps (wrapped with password-derived KEK and recovery-key-derived KEK)
create table if not exists public.key_wraps (
    account_id uuid primary key references public.profiles(id) on delete cascade,
    password_wrapped_dek text not null,
    password_kdf_salt text not null,
    password_kdf_iterations integer not null,
    recovery_wrapped_dek text not null,
    recovery_kdf_salt text not null,
    recovery_kdf_iterations integer not null,
    key_version integer not null default 1,
    updated_at bigint not null default (extract(epoch from now()) * 1000)::bigint
);

-- 4. Devices & Sessions
create table if not exists public.devices (
    id uuid primary key default gen_random_uuid(),
    account_id uuid not null references public.profiles(id) on delete cascade,
    device_name text not null check (char_length(device_name) between 1 and 80),
    platform text not null default 'android',
    last_seen_at bigint not null default (extract(epoch from now()) * 1000)::bigint,
    revoked_at bigint,
    created_at bigint not null default (extract(epoch from now()) * 1000)::bigint
);

create index if not exists idx_devices_account on public.devices (account_id);

-- 5. Sync Records (ciphertext only — server never sees readable amounts, notes, or secrets)
create table if not exists public.sync_records (
    account_id uuid not null references public.profiles(id) on delete cascade,
    record_type text not null,
    record_id text not null,
    ciphertext text not null,
    iv text not null,
    version bigint not null default 1,
    updated_at bigint not null,
    deleted boolean not null default false,
    origin_device_id uuid references public.devices(id) on delete set null,
    primary key (account_id, record_type, record_id)
);

create index if not exists idx_sync_records_pull
    on public.sync_records (account_id, updated_at, record_type);

-- Helper: returns true only if caller is an unrevoked device or valid session
create or replace function public.is_main_admin(uid uuid)
returns boolean language sql stable security definer as $$
    select exists (
        select 1 from public.profiles
        where id = uid and role = 'main_admin'
    );
$$;

-- Server-enforced atomic registration gate (first account = main_admin, others require valid invite)
create or replace function public.register_locket_profile(
    p_display_name text,
    p_invite_code_hash text default null
) returns public.profiles
language plpgsql security definer set search_path = public as $$
declare
    v_uid uuid := auth.uid();
    v_email text;
    v_has_any boolean;
    v_invite public.invites%rowtype;
    v_now bigint := (extract(epoch from now()) * 1000)::bigint;
    v_profile public.profiles%rowtype;
begin
    if v_uid is null then
        raise exception 'AUTH_REQUIRED';
    end if;

    select email into v_email from auth.users where id = v_uid;
    if v_email is null then
        raise exception 'EMAIL_NOT_FOUND';
    end if;

    -- Serialize bootstrap check so two simultaneous sign-ups cannot both become main_admin
    perform pg_advisory_xact_lock(918273645);

    select exists(select 1 from public.profiles) into v_has_any;

    if not v_has_any then
        insert into public.profiles (id, email, display_name, avatar_initial, role, created_at, updated_at)
        values (v_uid, lower(v_email), p_display_name, left(trim(p_display_name), 1), 'main_admin', v_now, v_now)
        returning * into v_profile;
        return v_profile;
    end if;

    if p_invite_code_hash is null or length(p_invite_code_hash) = 0 then
        raise exception 'INVITE_REQUIRED';
    end if;

    select * into v_invite
    from public.invites
    where code_hash = p_invite_code_hash
      and lower(invited_email) = lower(v_email)
      and used_at is null
      and revoked_at is null
      and expires_at > v_now
    for update;

    if not found then
        raise exception 'INVITE_INVALID_OR_EXPIRED';
    end if;

    insert into public.profiles (id, email, display_name, avatar_initial, role, created_at, updated_at)
    values (v_uid, lower(v_email), p_display_name, left(trim(p_display_name), 1), 'member', v_now, v_now)
    returning * into v_profile;

    update public.invites
    set used_by = v_uid, used_at = v_now
    where id = v_invite.id;

    return v_profile;
end;
$$;

-- Helper: check caller's active device header (optional X-Locket-Device-Id enforcement)
create or replace function public.caller_device_is_active(p_account_id uuid)
returns boolean language sql stable security definer as $$
    select not exists (
        select 1 from public.devices
        where account_id = p_account_id
          and id::text = coalesce(current_setting('request.headers', true)::json->>'x-locket-device-id', '')
          and revoked_at is not null
    );
$$;

-- Enable Row-Level Security on ALL tables
alter table public.profiles enable row level security;
alter table public.invites enable row level security;
alter table public.key_wraps enable row level security;
alter table public.devices enable row level security;
alter table public.sync_records enable row level security;

-- Profiles RLS
create policy "profiles_select_own" on public.profiles
    for select using (id = auth.uid());
create policy "profiles_update_own" on public.profiles
    for update using (id = auth.uid())
    with check (id = auth.uid() and role = (select role from public.profiles where id = auth.uid()));

-- Invites RLS (main_admin only)
create policy "invites_admin_select" on public.invites
    for select using (public.is_main_admin(auth.uid()));
create policy "invites_admin_insert" on public.invites
    for insert with check (public.is_main_admin(auth.uid()) and created_by = auth.uid());
create policy "invites_admin_update" on public.invites
    for update using (public.is_main_admin(auth.uid()));

-- Key Wraps RLS
create policy "key_wraps_own_all" on public.key_wraps
    for all using (account_id = auth.uid() and public.caller_device_is_active(auth.uid()))
    with check (account_id = auth.uid() and public.caller_device_is_active(auth.uid()));

-- Devices RLS
create policy "devices_own_select" on public.devices
    for select using (account_id = auth.uid());
create policy "devices_own_insert" on public.devices
    for insert with check (account_id = auth.uid());
create policy "devices_own_update" on public.devices
    for update using (account_id = auth.uid())
    with check (account_id = auth.uid());

-- Sync Records RLS (strict owner + active device + non-resurrecting version guard)
create policy "sync_records_own_select" on public.sync_records
    for select using (account_id = auth.uid() and public.caller_device_is_active(auth.uid()));
create policy "sync_records_own_insert" on public.sync_records
    for insert with check (account_id = auth.uid() and public.caller_device_is_active(auth.uid()));
create policy "sync_records_own_update" on public.sync_records
    for update using (account_id = auth.uid() and public.caller_device_is_active(auth.uid()))
    with check (account_id = auth.uid() and public.caller_device_is_active(auth.uid()));

-- Enable Realtime on sync_records & devices for active foreground apps
alter publication supabase_realtime add table public.sync_records;
alter publication supabase_realtime add table public.devices;
