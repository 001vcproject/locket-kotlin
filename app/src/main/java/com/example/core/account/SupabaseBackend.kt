package com.example.core.account

import com.example.core.config.SupabaseConfig
import com.example.core.crypto.CipherPayload
import com.example.core.crypto.CryptoEngine
import com.example.core.crypto.KeystoreProvider
import com.example.core.crypto.WrappedKey
import com.example.core.util.AppError
import com.example.core.util.AppResult
import com.example.core.util.PersianFormat
import com.example.core.util.SafeLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Real Supabase backend (Auth + PostgREST RPC/REST) for the dedicated
 * "Locket Kotlin" project. No extra dependencies: HttpURLConnection +
 * org.json, both already used elsewhere in the app.
 *
 * Security properties (enforced server-side, see
 * supabase/migrations/0001_locket_schema.sql):
 * - Mandatory account: first account ever = main_admin (bootstrap),
 *   every later registration needs a server-generated invite code
 *   bound to that email. The code travels once in sign-up metadata
 *   and is scrubbed server-side after use.
 * - Devices are bound to the GoTrue session_id; sync/key-wrap access
 *   requires an active device row for the caller's session
 *   (fail-closed). Revoking a device cuts its server access even
 *   though its access token stays cryptographically valid.
 * - Ciphertext only: the DEK never leaves the device unwrapped;
 *   key_wraps holds password/recovery wraps, sync_records holds
 *   AES-256-GCM envelopes.
 * - The refresh token is persisted encrypted with the Android
 *   Keystore device key. Access tokens live in memory + that store.
 *
 * Honest limits: email confirmation and email password-reset are NOT
 * active (no custom SMTP yet; mailer_autoconfirm is on server-side),
 * and recovery-key password reset cannot complete against Supabase
 * Auth without a session, so those paths return explicit Persian
 * errors instead of faking success. Realtime is not subscribed;
 * foreground syncOnce push/pull is the sync path.
 */
interface SupabaseTransport {
    data class Response(val status: Int, val body: String)

    /** Throws [IOException] on network failure. */
    fun request(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?
    ): Response
}

class UrlConnectionTransport : SupabaseTransport {

    /** Thrown when a request/response body exceeds the hard cap. */
    class BodyTooLargeException : IOException("HTTP body exceeds cap")

    override fun request(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?
    ): SupabaseTransport.Response {
        val bodyBytes = body?.toByteArray(Charsets.UTF_8)
        if (bodyBytes != null && bodyBytes.size > MAX_BODY_BYTES) {
            throw BodyTooLargeException()
        }
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 30_000
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (bodyBytes != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (bodyBytes != null) {
                conn.outputStream.use { it.write(bodyBytes) }
            }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            // Bounded read: a hostile/broken endpoint (or MITM on a
            // captive portal) must not OOM the app with an endless body.
            // 16 MiB still fits a full pull page (25 x 256 KiB records,
            // base64-inflated) with headroom.
            val text = stream?.use { readBoundedUtf8(it, MAX_BODY_BYTES) }.orEmpty()
            return SupabaseTransport.Response(status, text)
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val MAX_BODY_BYTES: Int = 16 * 1024 * 1024

        internal fun readBoundedUtf8(input: java.io.InputStream, maxBytes: Int): String {
            val out = java.io.ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) throw BodyTooLargeException()
                out.write(buffer, 0, read)
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }
}

interface SupabaseSessionStore {
    fun load(): String?
    fun save(json: String?)
}

/** Persists the session JSON encrypted with the Keystore device key when available. */
class FileSupabaseSessionStore(
    storageDir: File,
    private val keystore: KeystoreProvider?
) : SupabaseSessionStore {
    private val file = File(storageDir.apply { mkdirs() }, "supabase_session_v1.json")

    override fun load(): String? = try {
        if (!file.exists()) {
            null
        } else {
            val raw = file.readText(Charsets.UTF_8)
            val obj = JSONObject(raw)
            if (obj.has("ct") && keystore != null) {
                val payload = CipherPayload(obj.getString("ct"), obj.getString("iv"))
                keystore.decryptWithDeviceKey(payload).getOrNull()
                    ?.toString(Charsets.UTF_8)
            } else if (obj.has("plain")) {
                obj.getString("plain")
            } else {
                null
            }
        }
    } catch (e: Exception) {
        SafeLogger.w("Supabase", "Session store unreadable: ${e.javaClass.simpleName}")
        null
    }

    override fun save(json: String?) {
        try {
            if (json == null) {
                if (file.exists()) file.delete()
                return
            }
            val obj = if (keystore != null) {
                val payload = keystore.encryptWithDeviceKey(json.toByteArray(Charsets.UTF_8))
                JSONObject().put("ct", payload.ciphertextBase64).put("iv", payload.ivBase64)
            } else {
                JSONObject().put("plain", json)
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(obj.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(obj.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (e: Exception) {
            SafeLogger.w("Supabase", "Session store write failed: ${e.javaClass.simpleName}")
        }
    }
}

class SupabaseBackend(
    private val projectUrl: String = SupabaseConfig.PROJECT_URL,
    private val anonKey: String = SupabaseConfig.PUBLISHABLE_ANON_KEY,
    private val transport: SupabaseTransport = UrlConnectionTransport(),
    private val sessionStore: SupabaseSessionStore,
    private val kdfIterations: Int = CryptoEngine.DEFAULT_KDF_ITERATIONS,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) : AuthPort, AccountAdminPort, RemoteStorePort, RealtimePort, DeviceSessionPort {

    override val isCloudConnected: Boolean
        get() = SupabaseConfig.isConfigured

    private val mutex = Mutex()

    private data class Session(
        var accessToken: String,
        var refreshToken: String,
        var expiresAtSec: Long,
        var accountId: String,
        var deviceId: String?,
        var email: String
    )

    private var session: Session? = null
    private var sessionLoaded = false

    // ------------------------------------------------------------------
    // HTTP plumbing
    // ------------------------------------------------------------------

    internal sealed interface HttpOutcome {
        data class Ok(val status: Int, val body: String) : HttpOutcome
        data class Err(
            val error: AppError,
            val status: Int = 0,
            val rawBody: String = ""
        ) : HttpOutcome
    }

    private fun rawRequest(
        method: String,
        path: String,
        body: JSONObject?,
        accessToken: String?,
        prefer: String? = null
    ): HttpOutcome {
        val headers = mutableMapOf(
            "apikey" to anonKey,
            "Authorization" to "Bearer ${accessToken ?: anonKey}",
            "Accept" to "application/json"
        )
        if (prefer != null) headers["Prefer"] = prefer
        return try {
            val res = transport.request(method, projectUrl.trimEnd('/') + path, headers, body?.toString())
            if (res.body.length > UrlConnectionTransport.MAX_BODY_BYTES) {
                HttpOutcome.Err(AppError.ServerUnavailable, res.status)
            } else if (res.status in 200..299) {
                HttpOutcome.Ok(res.status, res.body)
            } else {
                HttpOutcome.Err(mapHttpError(res.status, res.body), res.status, res.body)
            }
        } catch (e: UrlConnectionTransport.BodyTooLargeException) {
            SafeLogger.w("Supabase", "HTTP body over cap")
            HttpOutcome.Err(AppError.ServerUnavailable)
        } catch (e: IOException) {
            SafeLogger.w("Supabase", "Network failure: ${e.javaClass.simpleName}")
            HttpOutcome.Err(AppError.NetworkOffline)
        } catch (e: Exception) {
            SafeLogger.w("Supabase", "Request failure: ${e.javaClass.simpleName}")
            HttpOutcome.Err(AppError.ServerUnavailable)
        }
    }

    /** Maps GoTrue/PostgREST errors to honest Persian AppErrors. Never echoes secrets. */
    internal fun mapHttpError(status: Int, body: String): AppError {
        val text = body.lowercase()
        return when {
            status == 429 -> AppError.RateLimited
            "invite_required" in text -> AppError.InviteInvalidOrExpired
            "device_revoked" in text -> AppError.DeviceRevoked
            "admin_required" in text -> AppError.AdminOnly
            "already_registered" in text || "user already registered" in text ||
                "already been registered" in text -> AppError.EmailAlreadyExists
            "invalid login credentials" in text || "invalid_credentials" in text ->
                AppError.WrongCredentials
            "email not confirmed" in text -> AppError.Validation(
                "ایمیل این حساب هنوز تأیید نشده است."
            )
            "stale_version" in text || "sync_record_rollback" in text ->
                AppError.Validation("نسخه جدیدتری از این رکورد روی سرور هست.")
            "sync_quota_exceeded" in text || "device_quota_exceeded" in text ->
                AppError.Validation("سقف ذخیره‌سازی سرور برای این حساب پر شده است.")
            "sync_record_stamp" in text ->
                AppError.Validation("زمان دستگاه با سرور همخوان نیست (خطای ساعت).")
            "sync_records_record_type_check" in text || "23514" in text || "record_type" in text ->
                AppError.Validation("نوع رکورد در طرح‌واره سرور پشتیبانی نمی‌شود.")
            status == 401 || status == 403 -> AppError.Unauthorized
            status >= 500 -> AppError.ServerUnavailable
            else -> AppError.Validation("درخواست به سرور ناموفق بود (کد $status).")
        }
    }

    /**
     * C-02: Classifies a single-row sync push rejection strictly.
     * ONLY explicit anti-rollback rejections become [PushRowResult.Superseded].
     * Auth, revoked device, rate limit, offline, and 5xx stay [PushRowResult.RetryableFailure].
     * Quota, clock skew, schema check violations, and other 4xx become [PushRowResult.PermanentFailure].
     */
    internal fun classifyPushRowFailure(
        env: EncryptedEnvelope,
        err: HttpOutcome.Err
    ): PushRowResult {
        val text = err.rawBody.lowercase()
        val isSuperseded = "stale_version" in text || "sync_record_rollback" in text
        return when {
            isSuperseded -> PushRowResult.Superseded(
                env,
                "نسخه جدیدتری از این رکورد روی سرور وجود دارد."
            )
            err.error == AppError.DeviceRevoked ||
                err.error == AppError.Unauthorized ||
                err.error == AppError.NetworkOffline ||
                err.error == AppError.ServerUnavailable ||
                err.error == AppError.RateLimited ||
                err.status == 0 ||
                err.status == 401 ||
                err.status == 429 ||
                err.status >= 500 ->
                PushRowResult.RetryableFailure(env, err.error)
            else ->
                PushRowResult.PermanentFailure(env, err.error)
        }
    }

    private fun parseJsonArray(body: String): JSONArray =
        if (body.isBlank()) JSONArray() else JSONArray(body)

    private fun parseJsonObject(body: String): JSONObject =
        if (body.isBlank()) JSONObject() else JSONObject(body)

    // ------------------------------------------------------------------
    // Session persistence / refresh
    // ------------------------------------------------------------------

    private fun loadSessionLocked(): Session? {
        if (!sessionLoaded) {
            sessionLoaded = true
            val raw = sessionStore.load()
            if (raw != null) {
                session = try {
                    val o = JSONObject(raw)
                    Session(
                        accessToken = o.getString("accessToken"),
                        refreshToken = o.getString("refreshToken"),
                        expiresAtSec = o.optLong("expiresAtSec", 0L),
                        accountId = o.getString("accountId"),
                        deviceId = o.optString("deviceId").ifBlank { null },
                        email = o.optString("email")
                    )
                } catch (e: Exception) {
                    null
                }
            }
        }
        return session
    }

    private fun persistSessionLocked() {
        val s = session
        if (s == null) {
            sessionStore.save(null)
            return
        }
        val o = JSONObject()
            .put("accessToken", s.accessToken)
            .put("refreshToken", s.refreshToken)
            .put("expiresAtSec", s.expiresAtSec)
            .put("accountId", s.accountId)
            .put("deviceId", s.deviceId ?: "")
            .put("email", s.email)
        sessionStore.save(o.toString())
    }

    private fun adoptAuthResponseLocked(body: String, fallbackEmail: String): Session? {
        val o = parseJsonObject(body)
        val access = o.optString("access_token")
        val refresh = o.optString("refresh_token")
        val user = o.optJSONObject("user")
        val uid = user?.optString("id").orEmpty()
        if (access.isBlank() || refresh.isBlank() || uid.isBlank()) return null
        val expiresIn = o.optLong("expires_in", 3600L)
        val s = Session(
            accessToken = access,
            refreshToken = refresh,
            expiresAtSec = clockMillis() / 1000 + expiresIn,
            accountId = uid,
            deviceId = session?.takeIf { it.accountId == uid }?.deviceId,
            email = user?.optString("email")?.ifBlank { fallbackEmail } ?: fallbackEmail
        )
        session = s
        sessionLoaded = true
        persistSessionLocked()
        return s
    }

    /** Returns a session with a fresh access token, refreshing if needed. Caller holds mutex. */
    private fun ensureSessionLocked(accountId: String? = null): AppResult<Session> {
        val s = loadSessionLocked()
            ?: return AppResult.Err(AppError.Unauthorized)
        if (accountId != null && s.accountId != accountId) {
            return AppResult.Err(AppError.Unauthorized)
        }
        val nowSec = clockMillis() / 1000
        if (s.expiresAtSec > nowSec + 60) return AppResult.Ok(s)
        val body = JSONObject().put("refresh_token", s.refreshToken)
        return when (val res = rawRequest("POST", "/auth/v1/token?grant_type=refresh_token", body, null)) {
            is HttpOutcome.Ok -> {
                val refreshed = adoptAuthResponseLocked(res.body, s.email)
                if (refreshed == null) AppResult.Err(AppError.Unauthorized)
                else AppResult.Ok(refreshed)
            }
            is HttpOutcome.Err -> {
                if (res.error == AppError.Unauthorized ||
                    res.error == AppError.WrongCredentials
                ) {
                    // Refresh token rejected (revoked/rotated elsewhere):
                    // drop the dead session so the UI routes to sign-in.
                    session = null
                    persistSessionLocked()
                    AppResult.Err(AppError.Unauthorized)
                } else {
                    res.let { AppResult.Err(it.error) }
                }
            }
        }
    }

    private fun rpcLocked(
        name: String,
        params: JSONObject,
        accessToken: String
    ): HttpOutcome = rawRequest("POST", "/rest/v1/rpc/$name", params, accessToken)

    // ------------------------------------------------------------------
    // Profile / key-wrap row mapping
    // ------------------------------------------------------------------

    private fun profileFromJson(o: JSONObject): AccountProfile = AccountProfile(
        id = o.getString("id"),
        email = o.optString("email"),
        displayName = o.optString("display_name"),
        avatarInitial = o.optString("avatar_initial").ifBlank { "ل" },
        role = if (o.optString("role") == "main_admin") AccountRole.MAIN_ADMIN else AccountRole.MEMBER,
        emailVerified = false,
        createdAt = o.optLong("created_at", 0L),
        updatedAt = o.optLong("updated_at", 0L)
    )

    private fun fetchProfileLocked(s: Session): AppResult<AccountProfile> {
        val path = "/rest/v1/profiles?id=eq.${enc(s.accountId)}&select=*"
        return when (val res = rawRequest("GET", path, null, s.accessToken)) {
            is HttpOutcome.Ok -> {
                val arr = parseJsonArray(res.body)
                if (arr.length() == 0) AppResult.Err(AppError.AccountNotFound)
                else AppResult.Ok(profileFromJson(arr.getJSONObject(0)))
            }
            is HttpOutcome.Err -> AppResult.Err(res.error)
        }
    }

    private fun keyWrapRow(
        accountId: String,
        passwordWrap: WrappedKey,
        recoveryWrap: WrappedKey,
        keyVersion: Int,
        recoveryVerifierHash: String? = null,
        recoveryVerifierSalt: String? = null,
        recoveryVerifierIterations: Int? = null
    ): JSONObject = JSONObject()
        .put("account_id", accountId)
        .put("password_wrapped_dek", passwordWrap.wrappedBase64)
        .put("password_kdf_salt", passwordWrap.saltBase64)
        .put("password_kdf_iterations", passwordWrap.iterations)
        .put("password_wrap_iv", passwordWrap.ivBase64)
        .put("recovery_wrapped_dek", recoveryWrap.wrappedBase64)
        .put("recovery_kdf_salt", recoveryWrap.saltBase64)
        .put("recovery_kdf_iterations", recoveryWrap.iterations)
        .put("recovery_wrap_iv", recoveryWrap.ivBase64)
        .put("key_version", keyVersion)
        .apply {
            if (recoveryVerifierHash != null && recoveryVerifierSalt != null && recoveryVerifierIterations != null) {
                put("recovery_verifier_hash", recoveryVerifierHash)
                put("recovery_verifier_salt", recoveryVerifierSalt)
                put("recovery_verifier_iterations", recoveryVerifierIterations)
            }
        }

    /**
     * A key-wrap write is only trusted when PostgREST returns
     * `return=representation` with EXACTLY ONE row for this account.
     * With `return=minimal`, a PATCH that matched zero rows (RLS/device
     * revocation, wrong account filter) still returned 2xx, so callers
     * reported e.g. a regenerated recovery key or changed password that
     * the server never stored — the user would save a dead key.
     */
    private fun keyWrapWriteConfirmed(outcome: HttpOutcome, accountId: String): HttpOutcome =
        when (outcome) {
            is HttpOutcome.Err -> outcome
            is HttpOutcome.Ok -> {
                val arr = runCatching { parseJsonArray(outcome.body) }.getOrNull()
                val row = if (arr != null && arr.length() == 1) {
                    runCatching { arr.getJSONObject(0) }.getOrNull()
                } else {
                    null
                }
                if (row != null && row.optString("account_id") == accountId) {
                    outcome
                } else {
                    SafeLogger.w("Supabase", "Key-wrap write not confirmed by exactly one row")
                    HttpOutcome.Err(AppError.ServerUnavailable, outcome.status)
                }
            }
        }

    private fun fetchKeyWrapsLocked(s: Session): AppResult<AccountKeyBundle> {
        val path = "/rest/v1/key_wraps?account_id=eq.${enc(s.accountId)}&select=*"
        return when (val res = rawRequest("GET", path, null, s.accessToken)) {
            is HttpOutcome.Ok -> {
                val arr = parseJsonArray(res.body)
                if (arr.length() != 1) {
                    // Exactly one wrap row per account (PK); zero or
                    // several means server state cannot be trusted.
                    AppResult.Err(AppError.EncryptionFailed)
                } else {
                    val o = arr.getJSONObject(0)
                    AppResult.Ok(
                        AccountKeyBundle(
                            accountId = s.accountId,
                            passwordWrap = WrappedKey(
                                wrappedBase64 = o.getString("password_wrapped_dek"),
                                ivBase64 = o.optString("password_wrap_iv"),
                                saltBase64 = o.getString("password_kdf_salt"),
                                iterations = o.getInt("password_kdf_iterations")
                            ),
                            recoveryWrap = WrappedKey(
                                wrappedBase64 = o.getString("recovery_wrapped_dek"),
                                ivBase64 = o.optString("recovery_wrap_iv"),
                                saltBase64 = o.getString("recovery_kdf_salt"),
                                iterations = o.getInt("recovery_kdf_iterations")
                            ),
                            keyVersion = o.optInt("key_version", 1)
                        )
                    )
                }
            }
            is HttpOutcome.Err -> AppResult.Err(res.error)
        }
    }

    private fun registerDeviceLocked(s: Session, deviceName: String): AppResult<String> {
        val params = JSONObject()
            .put("p_device_name", deviceName.ifBlank { "گوشی اندروید" })
            .put("p_platform", "android")
        return when (val res = rpcLocked("register_device", params, s.accessToken)) {
            is HttpOutcome.Ok -> {
                val o = parseJsonObject(res.body)
                val deviceId = o.optString("id")
                if (deviceId.isBlank()) {
                    AppResult.Err(AppError.ServerUnavailable)
                } else {
                    s.deviceId = deviceId
                    persistSessionLocked()
                    AppResult.Ok(deviceId)
                }
            }
            is HttpOutcome.Err -> AppResult.Err(res.error)
        }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    // ------------------------------------------------------------------
    // AuthPort
    // ------------------------------------------------------------------

    override suspend fun hasAnyAccount(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            when (val res = rawRequest(
                "POST", "/rest/v1/rpc/bootstrap_available", JSONObject(), null
            )) {
                is HttpOutcome.Ok -> res.body.trim() != "true"
                // Offline/unknown: do not promise bootstrap; the invite
                // form is shown and registration fails honestly offline.
                is HttpOutcome.Err -> true
            }
        }
    }

    override suspend fun register(
        email: String,
        password: String,
        displayName: String,
        inviteCode: String?,
        deviceName: String
    ): AppResult<Pair<AuthSession, String>> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cleanEmail = email.trim().lowercase()
            val cleanName = displayName.trim()
            if (!cleanEmail.contains("@") || cleanEmail.length < 5) {
                return@withLock AppResult.Err(AppError.Validation("لطفاً ایمیل معتبر وارد کنید."))
            }
            if (password.length < 8) {
                return@withLock AppResult.Err(
                    AppError.Validation("رمز عبور باید حداقل ۸ نویسه باشد.")
                )
            }
            if (cleanName.isEmpty()) {
                return@withLock AppResult.Err(
                    AppError.Validation("لطفاً نام نمایشی خود را وارد کنید.")
                )
            }
            val metadata = JSONObject().put("display_name", cleanName)
            val code = inviteCode?.trim().orEmpty()
            if (code.isNotEmpty()) metadata.put("invite_token", code)
            val authSecret = CryptoEngine.deriveAuthSecret(password, cleanEmail, kdfIterations)
            val wrapSecret = CryptoEngine.deriveDekWrappingSecret(password)
            val signUpBody = JSONObject()
                .put("email", cleanEmail)
                .put("password", authSecret)
                .put("data", metadata)
            val signUp = rawRequest("POST", "/auth/v1/signup", signUpBody, null)
            val s: Session = when (signUp) {
                is HttpOutcome.Err -> return@withLock AppResult.Err(
                    if (signUp.error == AppError.InviteInvalidOrExpired && code.isEmpty()) {
                        AppError.InviteRequired
                    } else {
                        signUp.error
                    }
                )
                is HttpOutcome.Ok -> adoptAuthResponseLocked(signUp.body, cleanEmail)
                    ?: run {
                        // No session in the sign-up response (should not
                        // happen with autoconfirm on): sign in directly.
                        val grant = JSONObject()
                            .put("email", cleanEmail).put("password", authSecret)
                        when (val g = rawRequest(
                            "POST", "/auth/v1/token?grant_type=password", grant, null
                        )) {
                            is HttpOutcome.Ok -> adoptAuthResponseLocked(g.body, cleanEmail)
                                ?: return@withLock AppResult.Err(AppError.ServerUnavailable)
                            is HttpOutcome.Err -> return@withLock AppResult.Err(g.error)
                        }
                    }
            }
            val deviceId = when (val d = registerDeviceLocked(s, deviceName)) {
                is AppResult.Ok -> d.value
                is AppResult.Err -> return@withLock AppResult.Err(d.error)
            }
            val profile = when (val p = fetchProfileLocked(s)) {
                is AppResult.Ok -> p.value
                is AppResult.Err -> return@withLock AppResult.Err(p.error)
            }
            val dek = CryptoEngine.generateDek()
            val recoveryKey = CryptoEngine.generateRecoveryKey()
            val pwWrap = CryptoEngine.wrapDekWithSecret(dek, wrapSecret, kdfIterations)
            val recWrap = CryptoEngine.wrapDekWithSecret(
                dek, CryptoEngine.normalizeRecoveryKey(recoveryKey), kdfIterations
            )
            val verifierSalt = CryptoEngine.generateRandomBytes(16)
            val verifierHash = CryptoEngine.deriveRecoveryVerifier(recoveryKey, verifierSalt, kdfIterations)
            val rowWithVerifier = keyWrapRow(
                accountId = s.accountId,
                passwordWrap = pwWrap,
                recoveryWrap = recWrap,
                keyVersion = 1,
                recoveryVerifierHash = verifierHash,
                recoveryVerifierSalt = CryptoEngine.b64Encode(verifierSalt),
                recoveryVerifierIterations = kdfIterations
            )
            // Insert-ONLY (no resolution=merge-duplicates): registration
            // must never overwrite an existing wrap row. An upsert here
            // would let a retried/duplicated registration silently replace
            // the account DEK wraps, orphaning every synced record.
            var insert = keyWrapWriteConfirmed(
                rawRequest(
                    "POST", "/rest/v1/key_wraps", rowWithVerifier, s.accessToken,
                    prefer = "return=representation"
                ),
                s.accountId
            )
            // Graceful fallback while migration 0003 is not yet applied on the live DB.
            if (insert is HttpOutcome.Err &&
                insert.status in listOf(400, 404) &&
                insert.rawBody.contains("recovery_verifier", ignoreCase = true)
            ) {
                val legacyRow = keyWrapRow(s.accountId, pwWrap, recWrap, 1)
                insert = keyWrapWriteConfirmed(
                    rawRequest(
                        "POST", "/rest/v1/key_wraps", legacyRow, s.accessToken,
                        prefer = "return=representation"
                    ),
                    s.accountId
                )
            }
            if (insert is HttpOutcome.Err && insert.error == AppError.NetworkOffline) {
                insert = keyWrapWriteConfirmed(
                    rawRequest(
                        "POST", "/rest/v1/key_wraps", rowWithVerifier, s.accessToken,
                        prefer = "return=representation"
                    ),
                    s.accountId
                )
            }
            if (insert is HttpOutcome.Err && insert.status == 409) {
                // A wrap row already exists. This is only safe to accept
                // when it is OUR row from an earlier attempt whose response
                // was lost: it must unwrap (with this password's wrap
                // secret) to exactly the DEK generated above. Anything
                // else means a different DEK owns the account — fail
                // instead of proceeding with a mismatched local DEK /
                // recovery key.
                val existing = fetchKeyWrapsLocked(s).getOrNull()
                val existingDek = existing?.let {
                    CryptoEngine.unwrapDekWithSecret(
                        it.passwordWrap, wrapSecret, logFailure = false
                    ).getOrNull()
                }
                val isOurRow = existingDek != null &&
                    java.security.MessageDigest.isEqual(existingDek, dek)
                existingDek?.fill(0)
                if (isOurRow) {
                    insert = HttpOutcome.Ok(200, "[]")
                }
            }
            when (insert) {
                is HttpOutcome.Ok -> AppResult.Ok(AuthSession(profile, deviceId, dek) to recoveryKey)
                is HttpOutcome.Err -> {
                    dek.fill(0)
                    AppResult.Err(insert.error)
                }
            }
        }
    }

    override suspend fun signIn(
        email: String,
        password: String,
        deviceName: String
    ): AppResult<AuthSession> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cleanEmail = email.trim().lowercase()
            val authSecret = CryptoEngine.deriveAuthSecret(password, cleanEmail, kdfIterations)
            val wrapSecret = CryptoEngine.deriveDekWrappingSecret(password)
            var usedLegacyAuth = false
            val s = when (val g = rawRequest(
                "POST", "/auth/v1/token?grant_type=password",
                JSONObject().put("email", cleanEmail).put("password", authSecret), null
            )) {
                is HttpOutcome.Ok -> adoptAuthResponseLocked(g.body, cleanEmail)
                    ?: return@withLock AppResult.Err(AppError.ServerUnavailable)
                is HttpOutcome.Err -> if (g.error == AppError.WrongCredentials) {
                    // H-11: transparent legacy fallback so existing accounts (e.g., main_admin)
                    // continue signing in and migrate cleanly to separated auth/wrap secrets.
                    when (val legacy = rawRequest(
                        "POST", "/auth/v1/token?grant_type=password",
                        JSONObject().put("email", cleanEmail).put("password", password), null
                    )) {
                        is HttpOutcome.Ok -> {
                            usedLegacyAuth = true
                            adoptAuthResponseLocked(legacy.body, cleanEmail)
                                ?: return@withLock AppResult.Err(AppError.ServerUnavailable)
                        }
                        is HttpOutcome.Err -> return@withLock AppResult.Err(legacy.error)
                    }
                } else {
                    return@withLock AppResult.Err(g.error)
                }
            }
            val deviceId = when (val d = registerDeviceLocked(s, deviceName)) {
                is AppResult.Ok -> d.value
                is AppResult.Err -> return@withLock AppResult.Err(d.error)
            }
            val profile = when (val p = fetchProfileLocked(s)) {
                is AppResult.Ok -> p.value
                is AppResult.Err -> return@withLock AppResult.Err(p.error)
            }
            val bundle = when (val b = fetchKeyWrapsLocked(s)) {
                is AppResult.Ok -> b.value
                is AppResult.Err -> return@withLock AppResult.Err(b.error)
            }
            var usedLegacyWrap = false
            val dek = if (usedLegacyAuth) {
                CryptoEngine.unwrapDekWithSecret(bundle.passwordWrap, password, logFailure = false).getOrNull()?.also {
                    usedLegacyWrap = true
                } ?: CryptoEngine.unwrapDekWithSecret(bundle.passwordWrap, wrapSecret, logFailure = false).getOrNull()
            } else {
                CryptoEngine.unwrapDekWithSecret(bundle.passwordWrap, wrapSecret, logFailure = false).getOrNull()
                    ?: CryptoEngine.unwrapDekWithSecret(bundle.passwordWrap, password, logFailure = false).getOrNull()?.also {
                        usedLegacyWrap = true
                    }
            } ?: run {
                SafeLogger.e("Crypto", "DEK unwrap failed for both current and legacy wrap secrets")
                return@withLock AppResult.Err(AppError.EncryptionFailed)
            }

            // H-11: Safe migration from legacy raw-password auth/wrap with rollback on failure.
            if (usedLegacyAuth || usedLegacyWrap) {
                val patchPath = "/rest/v1/key_wraps?account_id=eq.${enc(s.accountId)}"
                var nextVersion = bundle.keyVersion
                var wrapUpdated = false
                if (usedLegacyWrap) {
                    val upgradedWrap = CryptoEngine.wrapDekWithSecret(dek, wrapSecret, kdfIterations)
                    val patch = JSONObject()
                        .put("password_wrapped_dek", upgradedWrap.wrappedBase64)
                        .put("password_kdf_salt", upgradedWrap.saltBase64)
                        .put("password_kdf_iterations", upgradedWrap.iterations)
                        .put("password_wrap_iv", upgradedWrap.ivBase64)
                        .put("key_version", bundle.keyVersion + 1)
                    if (keyWrapWriteConfirmed(
                            rawRequest("PATCH", patchPath, patch, s.accessToken, prefer = "return=representation"),
                            s.accountId
                        ) is HttpOutcome.Ok
                    ) {
                        wrapUpdated = true
                        nextVersion = bundle.keyVersion + 1
                    }
                }
                if (usedLegacyAuth && (!usedLegacyWrap || wrapUpdated)) {
                    val authRes = rawRequest("PUT", "/auth/v1/user", JSONObject().put("password", authSecret), s.accessToken)
                    if (authRes is HttpOutcome.Err && wrapUpdated) {
                        val rollback = JSONObject()
                            .put("password_wrapped_dek", bundle.passwordWrap.wrappedBase64)
                            .put("password_kdf_salt", bundle.passwordWrap.saltBase64)
                            .put("password_kdf_iterations", bundle.passwordWrap.iterations)
                            .put("password_wrap_iv", bundle.passwordWrap.ivBase64)
                            .put("key_version", nextVersion + 1)
                        keyWrapWriteConfirmed(
                            rawRequest("PATCH", patchPath, rollback, s.accessToken, prefer = "return=representation"),
                            s.accountId
                        )
                    }
                }
            }
            AppResult.Ok(AuthSession(profile, deviceId, dek))
        }
    }

    override suspend fun regenerateRecoveryKey(
        accountId: String,
        dek: ByteArray
    ): AppResult<String> = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (dek.size != 32) return@withLock AppResult.Err(AppError.EncryptionFailed)
            val s = when (val r = ensureSessionLocked(accountId)) {
                is AppResult.Ok -> r.value
                is AppResult.Err -> return@withLock AppResult.Err(r.error)
            }
            val bundle = when (val b = fetchKeyWrapsLocked(s)) {
                is AppResult.Ok -> b.value
                is AppResult.Err -> return@withLock AppResult.Err(b.error)
            }
            val recoveryKey = CryptoEngine.generateRecoveryKey()
            val recWrap = CryptoEngine.wrapDekWithSecret(
                dek, CryptoEngine.normalizeRecoveryKey(recoveryKey), kdfIterations
            )
            val verifierSalt = CryptoEngine.generateRandomBytes(16)
            val verifierHash = CryptoEngine.deriveRecoveryVerifier(recoveryKey, verifierSalt, kdfIterations)
            val patch = JSONObject()
                .put("recovery_wrapped_dek", recWrap.wrappedBase64)
                .put("recovery_kdf_salt", recWrap.saltBase64)
                .put("recovery_kdf_iterations", recWrap.iterations)
                .put("recovery_wrap_iv", recWrap.ivBase64)
                .put("recovery_verifier_hash", verifierHash)
                .put("recovery_verifier_salt", CryptoEngine.b64Encode(verifierSalt))
                .put("recovery_verifier_iterations", kdfIterations)
                .put("key_version", bundle.keyVersion + 1)
            var res = keyWrapWriteConfirmed(
                rawRequest(
                    "PATCH", "/rest/v1/key_wraps?account_id=eq.${enc(accountId)}",
                    patch, s.accessToken, prefer = "return=representation"
                ),
                accountId
            )
            if (res is HttpOutcome.Err &&
                res.status in listOf(400, 404) &&
                res.rawBody.contains("recovery_verifier", ignoreCase = true)
            ) {
                patch.remove("recovery_verifier_hash")
                patch.remove("recovery_verifier_salt")
                patch.remove("recovery_verifier_iterations")
                res = keyWrapWriteConfirmed(
                    rawRequest(
                        "PATCH", "/rest/v1/key_wraps?account_id=eq.${enc(accountId)}",
                        patch, s.accessToken, prefer = "return=representation"
                    ),
                    accountId
                )
            }
            when (val out = res) {
                is HttpOutcome.Ok -> AppResult.Ok(recoveryKey)
                is HttpOutcome.Err -> AppResult.Err(out.error)
            }
        }
    }

    override suspend fun changePassword(
        accountId: String,
        currentPassword: String,
        newPassword: String
    ): AppResult<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (newPassword.length < 8) {
                return@withLock AppResult.Err(
                    AppError.Validation("رمز عبور جدید باید حداقل ۸ نویسه باشد.")
                )
            }
            val s = when (val r = ensureSessionLocked(accountId)) {
                is AppResult.Ok -> r.value
                is AppResult.Err -> return@withLock AppResult.Err(r.error)
            }
            val bundle = when (val b = fetchKeyWrapsLocked(s)) {
                is AppResult.Ok -> b.value
                is AppResult.Err -> return@withLock AppResult.Err(b.error)
            }
            val currentWrapSecret = CryptoEngine.deriveDekWrappingSecret(currentPassword)
            val dek = CryptoEngine.unwrapDekWithSecret(bundle.passwordWrap, currentWrapSecret, logFailure = false).getOrNull()
                ?: CryptoEngine.unwrapDekWithSecret(bundle.passwordWrap, currentPassword, logFailure = false).getOrNull()
                ?: return@withLock AppResult.Err(AppError.WrongCurrentPassword)
            try {
                val newWrapSecret = CryptoEngine.deriveDekWrappingSecret(newPassword)
                val newAuthSecret = CryptoEngine.deriveAuthSecret(newPassword, s.email, kdfIterations)
                val newWrap = CryptoEngine.wrapDekWithSecret(dek, newWrapSecret, kdfIterations)
                val patch = JSONObject()
                    .put("password_wrapped_dek", newWrap.wrappedBase64)
                    .put("password_kdf_salt", newWrap.saltBase64)
                    .put("password_kdf_iterations", newWrap.iterations)
                    .put("password_wrap_iv", newWrap.ivBase64)
                    .put("key_version", bundle.keyVersion + 1)
                val patchPath = "/rest/v1/key_wraps?account_id=eq.${enc(accountId)}"
                when (val res = keyWrapWriteConfirmed(
                    rawRequest(
                        "PATCH", patchPath, patch, s.accessToken,
                        prefer = "return=representation"
                    ),
                    accountId
                )) {
                    is HttpOutcome.Err -> return@withLock AppResult.Err(res.error)
                    is HttpOutcome.Ok -> Unit
                }
                val authBody = JSONObject().put("password", newAuthSecret)
                when (val res = rawRequest("PUT", "/auth/v1/user", authBody, s.accessToken)) {
                    is HttpOutcome.Ok -> AppResult.Ok(Unit)
                    is HttpOutcome.Err -> {
                        // Roll the wrap back so the old password keeps working.
                        val rollback = JSONObject()
                            .put("password_wrapped_dek", bundle.passwordWrap.wrappedBase64)
                            .put("password_kdf_salt", bundle.passwordWrap.saltBase64)
                            .put("password_kdf_iterations", bundle.passwordWrap.iterations)
                            .put("password_wrap_iv", bundle.passwordWrap.ivBase64)
                            .put("key_version", bundle.keyVersion + 2)
                        keyWrapWriteConfirmed(
                            rawRequest(
                                "PATCH", patchPath, rollback, s.accessToken,
                                prefer = "return=representation"
                            ),
                            accountId
                        )
                        AppResult.Err(res.error)
                    }
                }
            } finally {
                dek.fill(0)
            }
        }
    }

    override suspend fun resetPasswordWithRecoveryKey(
        email: String,
        recoveryKey: String,
        newPassword: String
    ): AppResult<AuthSession> = withContext(Dispatchers.IO) {
        val cleanEmail = email.trim().lowercase()
        val normalizedKey = CryptoEngine.normalizeRecoveryKey(recoveryKey)
        if (!cleanEmail.contains("@") || cleanEmail.length < 5) {
            return@withContext AppResult.Err(AppError.Validation("لطفاً ایمیل معتبر وارد کنید."))
        }
        if (normalizedKey.length < 16) {
            return@withContext AppResult.Err(AppError.WrongRecoveryKey)
        }
        if (newPassword.length < 8) {
            return@withContext AppResult.Err(
                AppError.Validation("رمز عبور جدید باید حداقل ۸ نویسه باشد.")
            )
        }

        val prepareBody = JSONObject()
            .put("action", "prepare")
            .put("email", cleanEmail)
        val prepareRes = mutex.withLock {
            rawRequest("POST", "/functions/v1/recovery-reset", prepareBody, null)
        }
        val prepJson = when (prepareRes) {
            is HttpOutcome.Ok -> parseJsonObject(prepareRes.body)
            is HttpOutcome.Err -> return@withContext AppResult.Err(mapRecoveryResetError(prepareRes))
        }

        val verifierSaltB64 = prepJson.optString("verifier_salt")
        val verifierIter = prepJson.optInt("verifier_iterations", kdfIterations)
        val expectedKeyVersion = prepJson.optInt("key_version", 1)
        val recWrap = WrappedKey(
            wrappedBase64 = prepJson.optString("recovery_wrapped_dek"),
            ivBase64 = prepJson.optString("recovery_wrap_iv"),
            saltBase64 = prepJson.optString("recovery_kdf_salt"),
            iterations = prepJson.optInt("recovery_kdf_iterations", kdfIterations)
        )
        if (verifierSaltB64.isBlank() || recWrap.wrappedBase64.isBlank() || recWrap.saltBase64.isBlank()) {
            return@withContext AppResult.Err(AppError.ServerUnavailable)
        }
        // Server-supplied KDF parameters are untrusted input: reject
        // out-of-bounds counts before deriving (downgrade / CPU DoS).
        if (!CryptoEngine.isKdfParamsInBounds(verifierIter) ||
            !CryptoEngine.isKdfParamsInBounds(recWrap.iterations)
        ) {
            return@withContext AppResult.Err(AppError.ServerUnavailable)
        }

        val verifierSalt = runCatching { CryptoEngine.b64Decode(verifierSaltB64) }.getOrNull()
            ?: return@withContext AppResult.Err(AppError.ServerUnavailable)
        val verifier = CryptoEngine.deriveRecoveryVerifier(normalizedKey, verifierSalt, verifierIter)

        val newWrapSecret = CryptoEngine.deriveDekWrappingSecret(newPassword)
        val newAuthSecret = CryptoEngine.deriveAuthSecret(newPassword, cleanEmail, kdfIterations)
        // Unwrap DEK locally and re-wrap under domain-separated wrap secret; raw password, recovery key and DEK never leave device.
        val dek = CryptoEngine.unwrapDekWithSecret(recWrap, normalizedKey, logFailure = false)
            .getOrNull() ?: return@withContext AppResult.Err(AppError.WrongRecoveryKey)
        val newPwWrap = try {
            CryptoEngine.wrapDekWithSecret(dek, newWrapSecret, kdfIterations)
        } finally {
            dek.fill(0)
        }

        val completeBody = JSONObject()
            .put("action", "complete")
            .put("email", cleanEmail)
            .put("recovery_verifier", verifier)
            .put("new_password", newAuthSecret)
            .put("password_wrapped_dek", newPwWrap.wrappedBase64)
            .put("password_kdf_salt", newPwWrap.saltBase64)
            .put("password_kdf_iterations", newPwWrap.iterations)
            .put("password_wrap_iv", newPwWrap.ivBase64)
            .put("expected_key_version", expectedKeyVersion)

        val completeRes = mutex.withLock {
            rawRequest("POST", "/functions/v1/recovery-reset", completeBody, null)
        }
        when (completeRes) {
            is HttpOutcome.Ok -> signIn(cleanEmail, newPassword, "گوشی اندروید")
            is HttpOutcome.Err -> AppResult.Err(mapRecoveryResetError(completeRes))
        }
    }

    private fun mapRecoveryResetError(err: HttpOutcome.Err): AppError {
        val text = err.rawBody.lowercase()
        return when {
            err.status == 404 || "not_found" in text -> AppError.Validation(
                "سرویس بازیابی رمز با کلید بازیابی روی سرور هنوز فعال نیست."
            )
            "recovery_not_enrolled" in text -> AppError.Validation(
                "برای این حساب هنوز تأییدکننده کلید بازیابی روی سرور ثبت نشده است. " +
                    "با رمز فعلی وارد شوید و کلید بازیابی را بازتولید کنید."
            )
            "invalid_recovery_key" in text -> AppError.WrongRecoveryKey
            "rate_limited" in text || err.status == 429 -> AppError.RateLimited
            "stale_key_version" in text -> AppError.Validation(
                "نسخه کلید حساب تغییر کرده است؛ لطفاً دوباره تلاش کنید."
            )
            err.error == AppError.NetworkOffline -> AppError.NetworkOffline
            else -> AppError.Validation(
                "بازیابی رمز عبور با کلید بازیابی در حال حاضر فعال نیست یا ناموفق بود."
            )
        }
    }

    override suspend fun requestEmailVerification(accountId: String): AppResult<Unit> =
        AppResult.Err(
            AppError.Validation(
                "تأیید ایمیل فعلاً فعال نیست، چون سرویس ایمیل سرور (SMTP) هنوز راه‌اندازی نشده است."
            )
        )

    override suspend fun requestEmailPasswordReset(email: String): AppResult<Unit> =
        AppResult.Err(
            AppError.Validation(
                "بازیابی رمز با ایمیل فعلاً فعال نیست، چون سرویس ایمیل سرور (SMTP) هنوز راه‌اندازی نشده است."
            )
        )

    override suspend fun signOut(accountId: String, deviceId: String): AppResult<Unit> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val s = loadSessionLocked()
                if (s != null && s.accountId == accountId) {
                    // Best effort server-side logout of this session only;
                    // local session is dropped regardless.
                    rawRequest("POST", "/auth/v1/logout?scope=local", JSONObject(), s.accessToken)
                    session = null
                    persistSessionLocked()
                }
                AppResult.Ok(Unit)
            }
        }

    // ------------------------------------------------------------------
    // AccountAdminPort
    // ------------------------------------------------------------------

    override suspend fun getProfile(accountId: String): AppResult<AccountProfile> =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val s = when (val r = ensureSessionLocked(accountId)) {
                    is AppResult.Ok -> r.value
                    is AppResult.Err -> return@withLock AppResult.Err(r.error)
                }
                fetchProfileLocked(s)
            }
        }

    override suspend fun updateProfile(
        accountId: String,
        displayName: String
    ): AppResult<AccountProfile> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val clean = displayName.trim()
            if (clean.isEmpty()) {
                return@withLock AppResult.Err(
                    AppError.Validation("نام نمایشی نمی‌تواند خالی باشد.")
                )
            }
            val s = when (val r = ensureSessionLocked(accountId)) {
                is AppResult.Ok -> r.value
                is AppResult.Err -> return@withLock AppResult.Err(r.error)
            }
            val patch = JSONObject()
                .put("display_name", clean.take(80))
                .put("avatar_initial", PersianFormat.initialOf(clean))
            when (val res = rawRequest(
                "PATCH", "/rest/v1/profiles?id=eq.${enc(accountId)}",
                patch, s.accessToken, prefer = "return=representation"
            )) {
                is HttpOutcome.Ok -> {
                    val arr = parseJsonArray(res.body)
                    if (arr.length() == 0) AppResult.Err(AppError.AccountNotFound)
                    else AppResult.Ok(profileFromJson(arr.getJSONObject(0)))
                }
                is HttpOutcome.Err -> AppResult.Err(res.error)
            }
        }
    }

    override suspend fun createInvite(
        adminAccountId: String,
        invitedEmail: String
    ): AppResult<CreatedInvite> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val s = when (val r = ensureSessionLocked(adminAccountId)) {
                is AppResult.Ok -> r.value
                is AppResult.Err -> return@withLock AppResult.Err(r.error)
            }
            val params = JSONObject().put("p_invited_email", invitedEmail.trim().lowercase())
            when (val res = rpcLocked("create_invite", params, s.accessToken)) {
                is HttpOutcome.Ok -> {
                    val arr = parseJsonArray(res.body)
                    if (arr.length() == 0) {
                        AppResult.Err(AppError.ServerUnavailable)
                    } else {
                        val o = arr.getJSONObject(0)
                        val record = InviteRecord(
                            id = o.getString("id"),
                            invitedEmail = o.optString("invited_email"),
                            codeHash = "",
                            createdBy = adminAccountId,
                            expiresAt = o.optLong("expires_at", 0L),
                            createdAt = o.optLong("created_at", 0L)
                        )
                        AppResult.Ok(CreatedInvite(record, o.getString("plain_code")))
                    }
                }
                is HttpOutcome.Err -> AppResult.Err(res.error)
            }
        }
    }

    override suspend fun listInvites(
        adminAccountId: String
    ): AppResult<List<InviteRecord>> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val s = when (val r = ensureSessionLocked(adminAccountId)) {
                is AppResult.Ok -> r.value
                is AppResult.Err -> return@withLock AppResult.Err(r.error)
            }
            when (val res = rpcLocked("list_invites", JSONObject(), s.accessToken)) {
                is HttpOutcome.Ok -> {
                    val arr = parseJsonArray(res.body)
                    val out = mutableListOf<InviteRecord>()
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        out.add(
                            InviteRecord(
                                id = o.getString("id"),
                                invitedEmail = o.optString("invited_email"),
                                codeHash = "",
                                createdBy = adminAccountId,
                                expiresAt = o.optLong("expires_at", 0L),
                                usedBy = if (o.isNull("used_by")) null else o.optString("used_by"),
                                usedAt = if (o.isNull("used_at")) null else o.optLong("used_at"),
                                revokedAt = if (o.isNull("revoked_at")) null else o.optLong("revoked_at"),
                                createdAt = o.optLong("created_at", 0L)
                            )
                        )
                    }
                    AppResult.Ok(out)
                }
                is HttpOutcome.Err -> AppResult.Err(res.error)
            }
        }
    }

    override suspend fun revokeInvite(
        adminAccountId: String,
        inviteId: String
    ): AppResult<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val s = when (val r = ensureSessionLocked(adminAccountId)) {
                is AppResult.Ok -> r.value
                is AppResult.Err -> return@withLock AppResult.Err(r.error)
            }
            val params = JSONObject().put("p_invite_id", inviteId)
            when (val res = rpcLocked("revoke_invite", params, s.accessToken)) {
                is HttpOutcome.Ok -> AppResult.Ok(Unit)
                is HttpOutcome.Err -> AppResult.Err(res.error)
            }
        }
    }

    // ------------------------------------------------------------------
    // RemoteStorePort (ciphertext only)
    // ------------------------------------------------------------------

    private fun envelopeToJson(env: EncryptedEnvelope, originDeviceId: String?): JSONObject {
        val o = JSONObject()
            .put("account_id", env.accountId)
            .put("record_type", env.recordType)
            .put("record_id", env.recordId)
            .put("ciphertext", env.ciphertextBase64)
            .put("iv", env.ivBase64)
            .put("version", env.version)
            .put("updated_at", env.updatedAt)
            .put("deleted", env.deleted)
        if (originDeviceId != null) o.put("origin_device_id", originDeviceId)
        return o
    }

    private fun envelopeFromJson(o: JSONObject): EncryptedEnvelope = EncryptedEnvelope(
        accountId = o.getString("account_id"),
        recordType = o.getString("record_type"),
        recordId = o.getString("record_id"),
        ciphertextBase64 = o.getString("ciphertext"),
        ivBase64 = o.getString("iv"),
        version = o.optLong("version", 1L),
        updatedAt = o.optLong("updated_at", 0L),
        deleted = o.optBoolean("deleted", false),
        originDeviceId = if (o.isNull("origin_device_id")) "" else o.optString("origin_device_id"),
        serverSeq = o.optLong("server_seq", 0L)
    )

    private fun isUuid(value: String): Boolean =
        Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
            .matches(value)

    override suspend fun pushBatch(
        accountId: String,
        deviceId: String,
        envelopes: List<EncryptedEnvelope>
    ): AppResult<List<EncryptedEnvelope>> = when (val typed = pushBatchTyped(accountId, deviceId, envelopes)) {
        is AppResult.Ok -> AppResult.Ok(
            typed.value.filterIsInstance<PushRowResult.Accepted>().map { it.stored }
        )
        is AppResult.Err -> AppResult.Err(typed.error)
    }

    override suspend fun pushBatchTyped(
        accountId: String,
        deviceId: String,
        envelopes: List<EncryptedEnvelope>
    ): AppResult<List<PushRowResult>> = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (envelopes.isEmpty()) return@withLock AppResult.Ok(emptyList())
            val s = when (val r = ensureSessionLocked(accountId)) {
                is AppResult.Ok -> r.value
                is AppResult.Err -> return@withLock AppResult.Err(r.error)
            }
            val origin = deviceId.takeIf { isUuid(it) } ?: s.deviceId
            val mine = envelopes.filter { it.accountId == accountId }
            val payload = JSONArray()
            mine.forEach { payload.put(envelopeToJson(it, origin)) }
            // PostgREST upsert takes a bare JSON array.
            val batch = rawArrayRequest(
                "/rest/v1/sync_records?on_conflict=account_id,record_type,record_id",
                payload, s.accessToken
            )
            when (batch) {
                is HttpOutcome.Ok -> {
                    val arr = parseJsonArray(batch.body)
                    val storedByKey = mutableMapOf<String, EncryptedEnvelope>()
                    for (i in 0 until arr.length()) {
                        val env = envelopeFromJson(arr.getJSONObject(i))
                        storedByKey["${env.accountId}|${env.recordType}|${env.recordId}"] = env
                    }
                    val results = mine.map { env ->
                        val stored = storedByKey["${env.accountId}|${env.recordType}|${env.recordId}"]
                        if (stored != null) PushRowResult.Accepted(env, stored)
                        else PushRowResult.RetryableFailure(env, AppError.ServerUnavailable)
                    }
                    AppResult.Ok(results)
                }
                is HttpOutcome.Err -> {
                    if (batch.error == AppError.DeviceRevoked ||
                        batch.error == AppError.Unauthorized ||
                        batch.error == AppError.NetworkOffline ||
                        batch.error == AppError.ServerUnavailable ||
                        batch.error == AppError.RateLimited
                    ) {
                        return@withLock AppResult.Err(batch.error)
                    }
                    // Likely a single-row rejection (anti-rollback, check constraint, etc.):
                    // retry row-by-row and return a strict typed outcome for EVERY row.
                    val results = mutableListOf<PushRowResult>()
                    for (env in mine) {
                        val single = JSONArray().put(envelopeToJson(env, origin))
                        when (val one = rawArrayRequest(
                            "/rest/v1/sync_records?on_conflict=account_id,record_type,record_id",
                            single, s.accessToken
                        )) {
                            is HttpOutcome.Ok -> {
                                val arr = parseJsonArray(one.body)
                                val stored = if (arr.length() > 0) envelopeFromJson(arr.getJSONObject(0)) else env
                                results.add(PushRowResult.Accepted(env, stored))
                            }
                            is HttpOutcome.Err -> {
                                val classified = classifyPushRowFailure(env, one)
                                results.add(classified)
                                if (classified is PushRowResult.RetryableFailure &&
                                    (classified.error == AppError.DeviceRevoked ||
                                        classified.error == AppError.Unauthorized ||
                                        classified.error == AppError.NetworkOffline ||
                                        classified.error == AppError.RateLimited)
                                ) {
                                    // Stop hammering the server on session/network failures; keep remaining rows untouched.
                                    break
                                }
                            }
                        }
                    }
                    AppResult.Ok(results)
                }
            }
        }
    }

    private fun rawArrayRequest(
        path: String,
        payload: JSONArray,
        accessToken: String
    ): HttpOutcome {
        val headers = mapOf(
            "apikey" to anonKey,
            "Authorization" to "Bearer $accessToken",
            "Accept" to "application/json",
            "Prefer" to "resolution=merge-duplicates,return=representation"
        )
        return try {
            val res = transport.request(
                "POST", projectUrl.trimEnd('/') + path, headers, payload.toString()
            )
            if (res.body.length > UrlConnectionTransport.MAX_BODY_BYTES) {
                HttpOutcome.Err(AppError.ServerUnavailable, res.status)
            } else if (res.status in 200..299) HttpOutcome.Ok(res.status, res.body)
            else HttpOutcome.Err(mapHttpError(res.status, res.body), res.status, res.body)
        } catch (e: UrlConnectionTransport.BodyTooLargeException) {
            HttpOutcome.Err(AppError.ServerUnavailable)
        } catch (e: IOException) {
            HttpOutcome.Err(AppError.NetworkOffline)
        } catch (e: Exception) {
            HttpOutcome.Err(AppError.ServerUnavailable)
        }
    }

    override suspend fun pullSince(
        accountId: String,
        deviceId: String,
        sinceUpdatedAt: Long
    ): AppResult<List<EncryptedEnvelope>> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val s = when (val r = ensureSessionLocked(accountId)) {
                is AppResult.Ok -> r.value
                is AppResult.Err -> return@withLock AppResult.Err(r.error)
            }
            val path = "/rest/v1/sync_records?account_id=eq.${enc(accountId)}" +
                "&updated_at=gt.$sinceUpdatedAt&order=updated_at.asc&limit=500&select=*"
            when (val res = rawRequest("GET", path, null, s.accessToken)) {
                is HttpOutcome.Ok -> {
                    val arr = parseJsonArray(res.body)
                    val out = mutableListOf<EncryptedEnvelope>()
                    for (i in 0 until arr.length()) out.add(envelopeFromJson(arr.getJSONObject(i)))
                    AppResult.Ok(out)
                }
                is HttpOutcome.Err -> AppResult.Err(res.error)
            }
        }
    }

    override suspend fun pullSinceSeq(
        accountId: String,
        deviceId: String,
        sinceSeq: Long,
        limit: Int
    ): AppResult<List<EncryptedEnvelope>> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val s = when (val r = ensureSessionLocked(accountId)) {
                is AppResult.Ok -> r.value
                is AppResult.Err -> return@withLock AppResult.Err(r.error)
            }
            val bounded = limit.coerceIn(1, 500)
            val path = "/rest/v1/sync_records?account_id=eq.${enc(accountId)}" +
                "&server_seq=gt.$sinceSeq&order=server_seq.asc&limit=$bounded&select=*"
            when (val res = rawRequest("GET", path, null, s.accessToken)) {
                is HttpOutcome.Ok -> {
                    val arr = parseJsonArray(res.body)
                    val out = mutableListOf<EncryptedEnvelope>()
                    for (i in 0 until arr.length()) out.add(envelopeFromJson(arr.getJSONObject(i)))
                    AppResult.Ok(out)
                }
                is HttpOutcome.Err -> AppResult.Err(res.error)
            }
        }
    }

    override suspend fun inspectRawStoredEnvelopes(
        accountId: String
    ): List<EncryptedEnvelope> = pullSinceSeq(accountId, "", 0L, 500).getOrNull().orEmpty()

    // ------------------------------------------------------------------
    // RealtimePort: not subscribed; foreground syncOnce is the path.
    // ------------------------------------------------------------------

    override fun observeChanges(accountId: String): Flow<EncryptedEnvelope> = emptyFlow()
    override fun startForeground() = Unit
    override fun stop() = Unit

    // ------------------------------------------------------------------
    // DeviceSessionPort
    // ------------------------------------------------------------------

    override suspend fun listDevices(
        accountId: String,
        currentDeviceId: String
    ): AppResult<List<DeviceSession>> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val s = when (val r = ensureSessionLocked(accountId)) {
                is AppResult.Ok -> r.value
                is AppResult.Err -> return@withLock AppResult.Err(r.error)
            }
            val path = "/rest/v1/devices?account_id=eq.${enc(accountId)}" +
                "&order=last_seen_at.desc&select=*"
            when (val res = rawRequest("GET", path, null, s.accessToken)) {
                is HttpOutcome.Ok -> {
                    val arr = parseJsonArray(res.body)
                    val out = mutableListOf<DeviceSession>()
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val id = o.getString("id")
                        val lastSeen = parseEpochMillis(o, "last_seen_at") ?: 0L
                        val firstSeen = parseEpochMillis(o, "created_at")
                            ?: parseEpochMillis(o, "first_seen_at")
                            ?: lastSeen
                        val revokedAt = if (o.isNull("revoked_at")) null
                            else parseEpochMillis(o, "revoked_at")
                        out.add(
                            DeviceSession(
                                id = id,
                                accountId = accountId,
                                deviceName = o.optString("device_name"),
                                platform = o.optString("platform", "android"),
                                lastSeenAt = lastSeen,
                                firstSeenAt = firstSeen,
                                revokedAt = revokedAt,
                                isCurrent = id == currentDeviceId
                            )
                        )
                    }
                    AppResult.Ok(out)
                }
                is HttpOutcome.Err -> AppResult.Err(res.error)
            }
        }
    }

    private fun parseEpochMillis(o: JSONObject, key: String): Long? {
        if (!o.has(key) || o.isNull(key)) return null
        val raw = o.opt(key) ?: return null
        return when (raw) {
            is Number -> raw.toLong()
            is String -> raw.toLongOrNull() ?: parseIso8601Millis(raw)
            else -> null
        }
    }

    private fun parseIso8601Millis(value: String): Long? {
        val cleaned = value.trim()
        if (cleaned.isEmpty()) return null
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'"
        )
        for (pattern in patterns) {
            val parsed = runCatching {
                val fmt = java.text.SimpleDateFormat(pattern, java.util.Locale.US)
                fmt.timeZone = java.util.TimeZone.getTimeZone("UTC")
                fmt.parse(cleaned)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    override suspend fun renameDevice(
        accountId: String,
        deviceId: String,
        newName: String
    ): AppResult<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val clean = newName.trim()
            if (clean.isEmpty()) {
                return@withLock AppResult.Err(
                    AppError.Validation("نام دستگاه نمی‌تواند خالی باشد.")
                )
            }
            val s = when (val r = ensureSessionLocked(accountId)) {
                is AppResult.Ok -> r.value
                is AppResult.Err -> return@withLock AppResult.Err(r.error)
            }
            val params = JSONObject()
                .put("p_device_id", deviceId).put("p_new_name", clean)
            when (val res = rpcLocked("rename_device", params, s.accessToken)) {
                is HttpOutcome.Ok -> AppResult.Ok(Unit)
                is HttpOutcome.Err -> AppResult.Err(res.error)
            }
        }
    }

    override suspend fun revokeDevice(
        accountId: String,
        deviceId: String
    ): AppResult<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val s = when (val r = ensureSessionLocked(accountId)) {
                is AppResult.Ok -> r.value
                is AppResult.Err -> return@withLock AppResult.Err(r.error)
            }
            val params = JSONObject().put("p_device_id", deviceId)
            when (val res = rpcLocked("revoke_device", params, s.accessToken)) {
                is HttpOutcome.Ok -> AppResult.Ok(Unit)
                is HttpOutcome.Err -> AppResult.Err(res.error)
            }
        }
    }

    override suspend fun signOutEverywhere(
        accountId: String,
        keepDeviceId: String?
    ): AppResult<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val s = when (val r = ensureSessionLocked(accountId)) {
                is AppResult.Ok -> r.value
                is AppResult.Err -> return@withLock AppResult.Err(r.error)
            }
            val params = JSONObject()
            if (keepDeviceId != null) params.put("p_keep_device_id", keepDeviceId)
            when (val res = rpcLocked("sign_out_everywhere", params, s.accessToken)) {
                is HttpOutcome.Ok -> AppResult.Ok(Unit)
                is HttpOutcome.Err -> AppResult.Err(res.error)
            }
        }
    }

    /**
     * True only when the server positively reports this device row as
     * revoked. Offline/unknown returns false so local unlock keeps
     * working without connectivity; server RLS still blocks a revoked
     * session from syncing.
     */
    override suspend fun isDeviceRevoked(accountId: String, deviceId: String): Boolean =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                if (!isUuid(deviceId)) return@withLock false
                val s = when (val r = ensureSessionLocked(accountId)) {
                    is AppResult.Ok -> r.value
                    is AppResult.Err -> return@withLock false
                }
                val path = "/rest/v1/devices?id=eq.${enc(deviceId)}&select=revoked_at"
                when (val res = rawRequest("GET", path, null, s.accessToken)) {
                    is HttpOutcome.Ok -> {
                        val arr = parseJsonArray(res.body)
                        arr.length() > 0 && !arr.getJSONObject(0).isNull("revoked_at")
                    }
                    is HttpOutcome.Err -> false
                }
            }
        }
}
