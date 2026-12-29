# Locket (`لاکت`)

Offline-first, Persian (`fa-IR`, strict RTL) personal Accounting, Notebook, and Vault Android app built with Kotlin, Jetpack Compose, Material 3, Room, and SQLCipher.

## Key Architecture & Security

- **Full-database encryption (`SQLCipher`)**: `locket_local.db` is encrypted at rest using `net.zetetic:sqlcipher-android:4.12.0` with a random 32-byte master key.
  - The database master key and per-account Data Encryption Key (DEK) are cryptographically wrapped with **PBKDF2-HMAC-SHA256** derived from the user's 4- or 6-digit PIN and with a Strong **`BiometricPrompt` `CryptoObject`** key inside Android Keystore.
  - On lock, the SQLCipher handle is closed and key byte arrays are zeroized.
  - Room `exportSchema = true` with schemas under `app/schemas/` and explicit versioned migrations (`MIGRATION_1_2`); zero destructive fallbacks.
- **Persistent encrypted sync outbox**:
  - Every Accounting, Notebook, and Vault record mutation (including deletes as tombstones and incremented versions) is serialized via `SyncRecordSerializer`, encrypted with AES-256-GCM under the account DEK, and persisted in the `sync_outbox` table inside the encrypted database. New ciphertexts are AAD-bound to their record metadata (account, type, id, version, stamp, tombstone; `locket-sync-v2:` marker, see `SyncRecordCrypto`) so they cannot be transplanted or replayed under different metadata; legacy unbound records already on the server remain readable and are upgraded the next time they change.
  - Corrupt/unreadable records are isolated in `sync_quarantine` so sync never stalls.
  - Per-account pull watermarks persist in `sync_meta`.
  - Conflict resolution is deterministic: higher `version` → tombstone (`deleted = true`) → newer `updatedAt` → lexicographical `originDeviceId`.
  - `LocalMockBackend` remains as the offline/test backend and **only ever holds ciphertext**; production builds use the live Supabase backend below.
- **Live Supabase backend** (`SupabaseBackend`, connected 2026-12-28 to the dedicated "Locket Kotlin" project, separate from the Flutter Locket project; see `supabase/SETUP_GUIDE.md` and `supabase/migrations/`):
  - Mandatory account: the first registered account is `main_admin`; every later registration needs a server-generated, email-bound invite code.
  - Devices are bound to the GoTrue session; sync/key-wrap access requires an active device row (fail-closed), so revoking a device cuts its server access.
  - Ciphertext only on the server: `key_wraps` holds password/recovery-wrapped DEKs, `sync_records` holds AES-256-GCM envelopes; the DEK never leaves the device unwrapped. Key-wrap writes are insert-only at registration and verified via `return=representation` (exactly one row) afterwards.
  - Auth/wrap secrets are domain-separated; the raw password is never sent to GoTrue or used directly as the DEK wrapping secret.
  - Recovery-key password reset goes through the `recovery-reset` Edge Function with a server-side recovery verifier (`supabase/migrations/0003_stage2_recovery_verifier.sql`); the recovery key and DEK never leave the device.
- **Neutral silent notifications**:
  - Bank transaction notifications use strictly neutral copy (`«تراکنش بانکی جدید»`), `setSilent(true)`, `VISIBILITY_SECRET`, and are grouped under the persistent shade summary notification whose sole text is `«لاکت فعال است»`. No bank name, direction, or amount is ever placed in a transaction notification.
  - When the encrypted database is locked, `LocketReminderReceiver` posts a neutral alert without opening the database.
- **Direct bank-SMS intake & encrypted locked-state spool**:
  - `DirectAndroidSmsSource` reads bank SMS messages from the 90-day inbox window when `READ_SMS` is granted (with progress & cancel controls); Share / Paste import stays available as an extra.
  - `BankSmsBroadcastReceiver` is a purely passive `SMS_RECEIVED` receiver (`BROADCAST_SMS`, lowest priority `-999`, never calls `abortBroadcast()`; it calls `goAsync()` with a bounded timeout and a guaranteed `finish()` so the passive spool write is not killed mid-flight, dispatching work onto a background `SupervisorJob + Dispatchers.IO` scope.
  - `LockedSmsSpool` seals incoming SMS candidates with AES-256-GCM (random IV per entry) via Android Keystore while the database is locked, drains them through `AccountingRepository.importMessages()` on unlock, and shreds the spool file immediately after parsing.
- **Pluggable module registry & backup restore**:
  - `ModuleRegistry` dynamically wires navigation tabs, screens, badges, global search, attention items, backup section keys, and sync record types with no hard-coded section count.
  - `SettingsScreen` provides both encrypted backup export and encrypted backup restore (with preview before applying).
- **Exact Rial math & Jalali calendar**:
  - All accounting values are stored and summed as exact `Long` Rial and displayed as integer Toman.
  - Jalali calendar uses `Asia/Tehran` timezone with Saturday→Friday week alignment and leap-year clamping.
- **Modules**:
  - **Accounting**: Iranian bank SMS parser, sender approval engine keyed by (canonical sender address, bank) so shared bulk numbers approve/reject per bank and address format variants cannot bypass rejection (DB v6, `MIGRATION_5_6`), fee-aware reconciliation (`feeRial` counted in the balance chain; `50,000` Rial / 5,000 Toman tolerance), internal transfer pairing, categories, Jalali monthly reports.
  - **Notebook**: Encrypted notes & checklists, 12 life reminder kinds with quiet hours (medication exempt), debts/installments/checks with exact remainder-safe schedules and Accounting links.
  - **Vault**: Login, TOTP (RFC 6238 + `otpauth://` parser), and token entries; password generator; safe search (never searches secrets); sensitive auto-clearing clipboard.
- **Appearance**: Standard 3-way System / Light / Dark Material 3 theme with bundled 4-weight `Vazirmatn` font.

## Build, Run & Test

### Prerequisites
- JDK 21 (or JDK 17+)
- Android SDK Platform 36 (`compileSdk = 36`, `targetSdk = 36`) and Build-Tools `36.0.0`

### Commands
```bash
# Run all local JVM & Robolectric unit tests
./gradlew :app:testDebugUnitTest

# Build debug APK
./gradlew :app:assembleDebug

# Build release APK (requires signing environment variables below)
export KEYSTORE_PATH=/path/to/your-upload-key.jks
export STORE_PASSWORD=...
export KEY_PASSWORD=...
./gradlew :app:assembleRelease
```

### Signing Configuration
- **Debug**: uses `debug.keystore` at project root (`android` / `androiddebugkey` / `android`). In CI it is restored from the stable `DEBUG_KEYSTORE_BASE64` GitHub Actions secret (so debug APKs keep one signing identity across runs); only if that secret is absent does CI generate an ephemeral keystore via `keytool` and warn.
- **Release**: reads `KEYSTORE_PATH`, `STORE_PASSWORD`, and `KEY_PASSWORD` from environment variables (alias `upload`). Never commit production keystores or passwords.

### CI Workflow
GitHub Actions workflow at `.github/workflows/android-ci.yml` uses the pre-installed Android SDK with explicit `platform-tools`, `platforms;android-36`, and `build-tools;36.0.0` packages, accepts SDK licenses, ensures a debug keystore exists, runs `./gradlew :app:testDebugUnitTest` and `./gradlew :app:assembleDebug`, and uploads test reports and the debug APK as artifacts.

## Honest Limitations & Current Status

1. **Direct SMS Permissions (`RECEIVE_SMS` / `READ_SMS`)**: Declared in `AndroidManifest.xml` for direct installation (APK sideloading), backed by the purely passive `BankSmsBroadcastReceiver` (priority `-999`, bounded `goAsync()`, never `abortBroadcast()`), `DirectAndroidSmsSource` (90-day import with progress/cancel), and `LockedSmsSpool`. Because of `RECEIVE_SMS` / `READ_SMS`, **this build is not eligible for the Google Play Creator Program** without removing direct SMS permissions and reverting to Share/Paste intake.
2. **Cloud Sync / Backend**: Live Supabase backend **is connected** (`SupabaseConfig` points at the dedicated Locket Kotlin project with the public anon/publishable key only; RLS + device-bound sessions enforce access). Honest limits that remain: email confirmation and email password-reset are **off** because no custom SMTP is configured yet (`mailer_autoconfirm` is on server-side, so email ownership is unverified and registration is gated by main-admin bootstrap + invite codes instead); Realtime is not subscribed — foreground `syncOnce` push/pull is the sync path; `LocalMockBackend` is only the offline/test fallback.
3. **Standalone Export Notes**:
   - `applicationId` is set to `ir.locket.locket`. `namespace` remains `com.example` (kept to satisfy AI Studio environment conventions and avoid churning every package/import across the codebase).
   - `metadata.json` is kept solely because the AI Studio platform requires it; it can be removed in a standalone GitHub repo.
   - `compileSdk` and `targetSdk` are now pinned to stable API `36`.
   - SQLCipher native `.so` libraries target Android ABIs (`arm64-v8a`, `armeabi-v7a`, `x86_64` Android); local Linux JVM Robolectric tests exercise Room migrations, schema export, key-wrapping, lockout, outbox persistence, and `SyncRecordApplier` via a test `SupportSQLiteOpenHelper.Factory` seam and should be verified on a real Android device/emulator for full SQLCipher native binary execution.
