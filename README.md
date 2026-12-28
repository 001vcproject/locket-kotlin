# Locket (`لاکت`)

Offline-first, Persian (`fa-IR`, strict RTL) personal Accounting, Notebook, and Vault Android app built with Kotlin, Jetpack Compose, Material 3, Room, and SQLCipher.

## Key Architecture & Security

- **Full-database encryption (`SQLCipher`)**: `locket_local.db` is encrypted at rest using `net.zetetic:sqlcipher-android:4.12.0` with a random 32-byte master key.
  - The database master key and per-account Data Encryption Key (DEK) are cryptographically wrapped with **PBKDF2-HMAC-SHA256** derived from the user's 4- or 6-digit PIN and with a Strong **`BiometricPrompt` `CryptoObject`** key inside Android Keystore.
  - On lock, the SQLCipher handle is closed and key byte arrays are zeroized.
  - Room `exportSchema = true` with schemas under `app/schemas/` and explicit versioned migrations (`MIGRATION_1_2`); zero destructive fallbacks.
- **Persistent encrypted sync outbox**:
  - Every Accounting, Notebook, and Vault record mutation (including deletes as tombstones and incremented versions) is serialized via `SyncRecordSerializer`, encrypted with AES-256-GCM under the account DEK, and persisted in the `sync_outbox` table inside the encrypted database.
  - Corrupt/unreadable records are isolated in `sync_quarantine` so sync never stalls.
  - Per-account pull watermarks persist in `sync_meta`.
  - Conflict resolution is deterministic: higher `version` → tombstone (`deleted = true`) → newer `updatedAt` → lexicographical `originDeviceId`.
  - `LocalMockBackend` runs fully offline and **only ever holds ciphertext**.
- **Neutral silent notifications**:
  - Bank transaction notifications use strictly neutral copy (`«تراکنش بانکی جدید»`), `setSilent(true)`, `VISIBILITY_SECRET`, and are grouped under the persistent shade summary notification (`«لاکت فعال است»`). No bank name, direction, or amount is ever placed in a transaction notification.
  - When the encrypted database is locked, `LocketReminderReceiver` posts a neutral alert without opening the database.
- **Encrypted locked-state SMS spool**:
  - `LockedSmsSpool` seals incoming shared SMS payloads with AES-256-GCM (random IV per entry) via Android Keystore while the database is locked, drains them through `AccountingRepository.importMessages()` on unlock, and shreds the spool file immediately after parsing.
- **Exact Rial math & Jalali calendar**:
  - All accounting values are stored and summed as exact `Long` Rial and displayed as integer Toman.
  - Jalali calendar uses `Asia/Tehran` timezone with Saturday→Friday week alignment and leap-year clamping.
- **Modules**:
  - **Accounting**: Iranian bank SMS parser, sender approval engine, fee-tolerant reconciliation (`50,000` Rial threshold), internal transfer pairing, categories, Jalali monthly reports.
  - **Notebook**: Encrypted notes & checklists, 12 life reminder kinds with quiet hours (medication exempt), debts/installments/checks with exact remainder-safe schedules and Accounting links.
  - **Vault**: Login, TOTP (RFC 6238 + `otpauth://` parser), and token entries; password generator; safe search (never searches secrets); sensitive auto-clearing clipboard.
- **Appearance**: Standard 3-way System / Light / Dark Material 3 theme with bundled 4-weight `Vazirmatn` font.

## Build, Run & Test

### Prerequisites
- JDK 21 (or JDK 17+)
- Android SDK with the platform version matching `app/build.gradle.kts` (`compileSdk = 37`)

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
- **Debug**: uses `debug.keystore` at project root (`android` / `androiddebugkey` / `android`).
- **Release**: reads `KEYSTORE_PATH`, `STORE_PASSWORD`, and `KEY_PASSWORD` from environment variables (alias `upload`). Never commit production keystores or passwords.

### CI Workflow
GitHub Actions workflow at `.github/workflows/android-ci.yml` runs `./gradlew :app:testDebugUnitTest` and `./gradlew :app:assembleDebug`, uploading test reports and the debug APK as artifacts.

## Honest Limitations & Current Status

1. **Direct SMS Permissions (`RECEIVE_SMS` / `READ_SMS`)**: Not declared in `AndroidManifest.xml` in this build because those permissions are prohibited on the Google Play Creator Program. Compliant Share / Paste import is active today, backed by `LockedSmsSpool` (AES-256-GCM locked-state queue) and the `SmsSource` abstraction.
2. **Cloud Sync / Backend**: Live Supabase backend is **not connected yet**. `SupabaseConfig` contains placeholders and the app honestly runs in local offline mode against `LocalMockBackend`.
3. **Standalone Export Notes**:
   - `applicationId` is set to `ir.locket.locket`. `namespace` remains `com.example` to keep existing Kotlin packages and `R` imports intact without churn.
   - `metadata.json` is retained solely for AI Studio platform compatibility and can be removed when maintaining a standalone GitHub fork.
   - `compileSdk`/`targetSdk` (37) and AI Studio `signingConfigs` in `app/build.gradle.kts` were preserved for compatibility with the current build container.
   - SQLCipher native `.so` libraries target Android ABIs (`arm64-v8a`, `armeabi-v7a`, `x86_64` Android); local Linux JVM Robolectric tests exercise Room migrations, schema export, key-wrapping, lockout, and outbox persistence via a test `SupportSQLiteOpenHelper.Factory` seam and should be verified on a real Android device/emulator for full SQLCipher native binary execution.
