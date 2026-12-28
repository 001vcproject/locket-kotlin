-- Stage 2 (C-04): Domain-separated recovery key verifier columns + rate-limit table.
-- NOT YET APPLIED LIVE to mthlcoisnwacsefgemwv from this build environment.
-- Idempotent: safe to run multiple times.

alter table public.key_wraps
    add column if not exists recovery_verifier_hash text
        check (recovery_verifier_hash is null or char_length(recovery_verifier_hash) between 32 and 512),
    add column if not exists recovery_verifier_salt text
        check (recovery_verifier_salt is null or char_length(recovery_verifier_salt) between 16 and 512),
    add column if not exists recovery_verifier_iterations integer
        check (recovery_verifier_iterations is null or recovery_verifier_iterations between 10000 and 5000000);

-- Rate-limiting & audit log for recovery-key resets.
-- Service-role only: no anon/authenticated policies or grants.
create table if not exists public.recovery_reset_attempts (
    id bigint generated always as identity primary key,
    email_hash text not null check (email_hash ~ '^[0-9a-f]{64}$'),
    ip_hash text not null default '' check (char_length(ip_hash) <= 64),
    succeeded boolean not null default false,
    attempted_at bigint not null default (extract(epoch from now()) * 1000)::bigint
);

create index if not exists recovery_reset_attempts_email_time_idx
    on public.recovery_reset_attempts (email_hash, attempted_at desc);

create index if not exists recovery_reset_attempts_ip_time_idx
    on public.recovery_reset_attempts (ip_hash, attempted_at desc);

alter table public.recovery_reset_attempts enable row level security;
revoke all on table public.recovery_reset_attempts from anon, authenticated;
