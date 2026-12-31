-- Allow 'category_rule' in public.sync_records.record_type for encrypted
-- E2E sync of user-saved merchant/keyword smart category rules.
--
-- Target project: "Locket Kotlin" (ref mthlcoisnwacsefgemwv, eu-central-1).
-- Idempotent: safe to run multiple times.
--
-- Canonical client record types (must stay in sync with
-- SyncRecordSerializer.ALL_RECORD_TYPES):
--   bank_sender, bank_account, bank_transaction, tx_category,
--   note, reminder, debt, debt_payment, vault_item, other_asset,
--   settings, category_rule

do $$
declare
    con record;
begin
    for con in
        select c.conname
          from pg_constraint c
          join pg_class t on t.oid = c.conrelid
          join pg_namespace n on n.oid = t.relnamespace
         where n.nspname = 'public'
           and t.relname = 'sync_records'
           and c.contype = 'c'
           and pg_get_constraintdef(c.oid) ilike '%record_type%'
    loop
        execute format('alter table public.sync_records drop constraint %I', con.conname);
    end loop;

    alter table public.sync_records
        add constraint sync_records_record_type_check
        check (record_type in (
            'bank_sender', 'bank_account', 'bank_transaction', 'tx_category',
            'note', 'reminder', 'debt', 'debt_payment', 'vault_item', 'other_asset',
            'settings', 'category_rule'
        ));
end;
$$;
