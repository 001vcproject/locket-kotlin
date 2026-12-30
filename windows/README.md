# Locket for Windows (`لاکت`)

Windows companion to the Android Locket app: same Supabase account, same
end-to-end-encrypted data, no SMS. Bank accounts/transactions are created on
the phone from bank SMS and sync here; everything else (other assets, notes,
reminders, debts, vault, card details, transaction categories/reasons) can be
created and edited on Windows and syncs back to the phone.

Built with .NET 8 + Avalonia, code-only UI (no XAML), Persian RTL with the
bundled Vazirmatn fonts from `app/src/main/res/font/`, L logo icon.

## What is implemented

- **Sign-in** exactly like Android: domain-separated auth secret
  (PBKDF2-HMAC-SHA256 over UTF-8 bytes, 120k iterations), transparent legacy
  raw-password fallback with safe migration + rollback, `register_device`
  with platform `windows`, profile fetch, `key_wraps` DEK unwrap
  (wrap secret, legacy fallback). The raw password and the unwrapped DEK
  never leave the device.
- **PIN lock**: 4- or 6-digit PIN. The `{dek, dbk}` bundle is wrapped with a
  PBKDF2 KEK from the PIN (60k iterations, verified strictly by the GCM tag,
  no separate PIN hash) and then with Windows DPAPI (CurrentUser) as the
  outer device layer — the counterpart of Android's Keystore outer wrap.
  Failed attempts get Android's exponential lockout penalties
  (3→15s, 4→30s, 5→60s, 6→180s, 7+→600s). Auto-lock after inactivity
  (configurable), manual lock, change PIN, sign out (wipes local data).
- **Encrypted local store**: the whole local document (records, outbox,
  quarantine, pull cursor, cached TGJU rates, settings, Supabase session) is
  AES-256-GCM encrypted under a random 32-byte database key that only the
  PIN bundle can unwrap. Writes are atomic (temp file + replace), so a data
  change and its outbox entry commit together. Location:
  `%LocalAppData%\Locket\` (`auth.json` + `locket-store-v1.json`).
- **Sync**: AAD v2 envelopes byte-identical to Android
  (`locket-sync-v2:` prefix; AAD = length-prefixed
  `[domain, accountId, type, id, version, updatedAt, deleted]`), legacy
  unbound records still readable, unknown `locket-sync-v*` markers fail
  closed. Persistent encrypted outbox, batched typed push (only Accepted
  rows leave the outbox), `server_seq` pull with 1000-seq overlap window +
  seen-set, decrypt failures quarantined with the cursor clamped before
  them, deterministic merge (version → tombstone → updatedAt →
  originDeviceId), superseded pushes re-queued bumped above the remote.
  Auto-sync ~1.5s after each change, on unlock, and manually from Settings.
- **Generic records**: every record is a `JsonObject`; unknown fields written
  by other app versions are preserved verbatim through load/edit/save/sync.
- **Sections**: Home (total wealth, daily rates, upcoming reminders, debts,
  recent transactions), Accounting (accounts + card details reveal/copy/edit,
  transactions with search + category/reason edit, other assets CRUD valued
  from TGJU, daily rates), Notebook (notes/checklists, reminders, debts/
  checks with payments), Vault (email hierarchy: inboxes → sites → extra
  fields/tokens/TOTP, reveal/copy with 30s clipboard auto-clear, trash),
  Settings (sync status/now, hide amounts, auto-lock, change PIN, lock,
  sign out).
- **Money/calendar**: exact Rial stored, integer Toman displayed
  (truncation), Jalali calendar (Asia/Tehran, Saturday-first), Persian digits
  everywhere except card numbers/secrets.
- **TGJU rates**: same allowlisted HTTPS endpoints and parsing rules as
  Android (`call1`/`call2.tgju.org/ajax.json`); a price is never invented.

## Honest limits

- No SMS intake on Windows (by design): new bank accounts/transactions only
  appear after the phone imports them. Account balances are read-only here;
  only card details / display name / visibility are editable.
- Reminder notifications fire on the phone; Windows shows and edits
  reminders but does not post OS notifications. Completing a recurring
  reminder advances it to the next occurrence, like Android.
- If you sign in again and choose a different PIN than the existing local
  bundle, the local store is recreated and re-pulled from the server;
  changes that had not synced yet would be lost.
- No registration, invite management, password change, or recovery-key flow
  on Windows yet — sign-in to an existing account only. Use the phone for
  those.
- The PIN lockout clock is wall-clock based (Android additionally uses a
  monotonic/boot-count guard); changing the system clock can shorten a
  lockout. The PIN + DPAPI wrapping itself is unaffected.
- The shipped `Locket.exe` is unsigned; SmartScreen will show
  "More info → Run anyway" on first launch.
- On Linux (dev only) there is no DPAPI: the PIN bundle stores only the
  inner PIN wrap, flagged `outer="none-dev"`. The Windows build always uses
  DPAPI.

## Build, test, screenshot

```bash
# from windows/
dotnet build Locket.csproj -f net8.0            # Linux/dev build (self-test + screenshots)
dotnet run --project Locket.csproj -f net8.0 -- --selftest
dotnet run --project Locket.csproj -f net8.0 -- --screenshot screenshots

# shipped single-file Windows exe (cross-builds from Linux too)
dotnet publish Locket.csproj -f net8.0-windows10.0.19041.0 -c Release -r win-x64 \
  --self-contained true -p:PublishSingleFile=true -o publish
# -> publish/Locket.exe
```

The self-test covers PBKDF2/auth-secret/AAD vectors cross-checked against an
independent computation, sync merge rules, Jalali anchors, Toman truncation,
card/IBAN validation, TGJU parsing, encrypted-store + PIN-bundle round-trips,
unknown-field preservation, vault hierarchy, and the RFC 6238 TOTP vector.
It uses no network and no real credentials/data; screenshots use clearly
fake demo data.

## CI

`.github/workflows/windows.yml` builds on `windows-latest`, runs the
self-test, publishes the single-file `Locket.exe`, uploads it as an artifact,
and on `v*.*.*` tags attaches `Locket-<tag>-win-x64.exe` (+ SHA256SUMS) to
the GitHub release.
