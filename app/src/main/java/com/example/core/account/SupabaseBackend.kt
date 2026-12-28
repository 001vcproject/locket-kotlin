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
    override fun request(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?
    ): SupabaseTransport.Response {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 30_000
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return SupabaseTransport.Response(status, text)
        } finally {
            conn.disconnect()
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

    private sealed interface HttpOutcome {
        data class Ok(val status: Int, val body: String) : HttpOutcome
        data class Err(val error: AppError) : HttpOutcome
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
            if (res.status in 200..299) {
                HttpOutcome.Ok(res.status, res.body)
            } else {
                HttpOutcome.Err(mapHttpError(res.status, res.body))
            }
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
            status == 401 || status == 403 -> AppError.Unauthorized
            status >= 500 -> AppError.ServerUnavailable
            else -> AppError.Validation("درخواست به سرور ناموفق بود (کد $status).")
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
        keyVersion: Int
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

    private fun fetchKeyWrapsLocked(s: Session): AppResult<AccountKeyBundle> {
        val path = "/rest/v1/key_wraps?account_id=eq.${enc(s.accountId)}&select=*"
        return when (val res = rawRequest("GET", path, null, s.accessToken)) {
            is HttpOutcome.Ok -> {
                val arr = parseJsonArray(res.body)
                if (arr.length() == 0) {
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
            val signUpBody = JSONObject()
                .put("email", cleanEmail)
                .put("password", password)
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
                            .put("email", cleanEmail).put("password", password)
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
            val pwWrap = CryptoEngine.wrapDekWithSecret(dek, password, kdfIterations)
            val recWrap = CryptoEngine.wrapDekWithSecret(
                dek, CryptoEngine.normalizeRecoveryKey(recoveryKey), kdfIterations
            )
            val row = keyWrapRow(s.accountId, pwWrap, recWrap, 1)
            var insert = rawRequest(
                "POST", "/rest/v1/key_wraps", row, s.accessToken,
                prefer = "resolution=merge-duplicates,return=minimal"
            )
            if (insert is HttpOutcome.Err && insert.error == AppError.NetworkOffline) {
                insert = rawRequest(
                    "POST", "/rest/v1/key_wraps", row, s.accessToken,
                    prefer = "resolution=merge-duplicates,return=minimal"
                )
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
            val grant = JSONObject().put("email", cleanEmail).put("password", password)
            val s = when (val g = rawRequest(
                "POST", "/auth/v1/token?grant_type=password", grant, null
            )) {
                is HttpOutcome.Ok -> adoptAuthResponseLocked(g.body, cleanEmail)
                    ?: return@withLock AppResult.Err(AppError.ServerUnavailable)
                is HttpOutcome.Err -> return@withLock AppResult.Err(g.error)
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
            val dek = CryptoEngine.unwrapDekWithSecret(bundle.passwordWrap, password)
                .getOrNull() ?: return@withLock AppResult.Err(AppError.EncryptionFailed)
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
            val patch = JSONObject()
                .put("recovery_wrapped_dek", recWrap.wrappedBase64)
                .put("recovery_kdf_salt", recWrap.saltBase64)
                .put("recovery_kdf_iterations", recWrap.iterations)
                .put("recovery_wrap_iv", recWrap.ivBase64)
                .put("key_version", bundle.keyVersion + 1)
            when (val res = rawRequest(
                "PATCH", "/rest/v1/key_wraps?account_id=eq.${enc(accountId)}",
                patch, s.accessToken, prefer = "return=minimal"
            )) {
                is HttpOutcome.Ok -> AppResult.Ok(recoveryKey)
                is HttpOutcome.Err -> AppResult.Err(res.error)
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
            val dek = CryptoEngine.unwrapDekWithSecret(bundle.passwordWrap, currentPassword)
                .getOrNull() ?: return@withLock AppResult.Err(AppError.WrongCurrentPassword)
            try {
                val newWrap = CryptoEngine.wrapDekWithSecret(dek, newPassword, kdfIterations)
                val patch = JSONObject()
                    .put("password_wrapped_dek", newWrap.wrappedBase64)
                    .put("password_kdf_salt", newWrap.saltBase64)
                    .put("password_kdf_iterations", newWrap.iterations)
                    .put("password_wrap_iv", newWrap.ivBase64)
                    .put("key_version", bundle.keyVersion + 1)
                val patchPath = "/rest/v1/key_wraps?account_id=eq.${enc(accountId)}"
                when (val res = rawRequest(
                    "PATCH", patchPath, patch, s.accessToken, prefer = "return=minimal"
                )) {
                    is HttpOutcome.Err -> return@withLock AppResult.Err(res.error)
                    is HttpOutcome.Ok -> Unit
                }
                val authBody = JSONObject().put("password", newPassword)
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
                        rawRequest(
                            "PATCH", patchPath, rollback, s.accessToken,
                            prefer = "return=minimal"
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
    ): AppResult<AuthSession> = AppResult.Err(
        AppError.Validation(
            "بازیابی رمز عبور با کلید بازیابی در نسخه ابری هنوز فعال نیست؛ " +
                "کلید بازیابی را نگه دارید تا این مسیر با راه‌اندازی ایمیل سرور فعال شود."
        )
    )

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
    ): AppResult<List<EncryptedEnvelope>> = withContext(Dispatchers.IO) {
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
                    val out = mutableListOf<EncryptedEnvelope>()
                    for (i in 0 until arr.length()) out.add(envelopeFromJson(arr.getJSONObject(i)))
                    AppResult.Ok(out)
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
                    // Likely an anti-rollback rejection of one row:
                    // retry row-by-row so one superseded record cannot
                    // stall the whole outbox. A row the server rejects
                    // as stale/rollback is treated as superseded (the
                    // pull side reconciles); other errors surface.
                    val accepted = mutableListOf<EncryptedEnvelope>()
                    for (env in mine) {
                        val single = JSONArray().put(envelopeToJson(env, origin))
                        when (val one = rawArrayRequest(
                            "/rest/v1/sync_records?on_conflict=account_id,record_type,record_id",
                            single, s.accessToken
                        )) {
                            is HttpOutcome.Ok -> {
                                val arr = parseJsonArray(one.body)
                                if (arr.length() > 0) {
                                    accepted.add(envelopeFromJson(arr.getJSONObject(0)))
                                } else {
                                    accepted.add(env)
                                }
                            }
                            is HttpOutcome.Err -> {
                                if (one.error is AppError.Validation ||
                                    one.error == AppError.Unauthorized
                                ) {
                                    accepted.add(env)
                                } else {
                                    return@withLock AppResult.Err(one.error)
                                }
                            }
                        }
                    }
                    AppResult.Ok(accepted)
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
            if (res.status in 200..299) HttpOutcome.Ok(res.status, res.body)
            else HttpOutcome.Err(mapHttpError(res.status, res.body))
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
                        out.add(
                            DeviceSession(
                                id = id,
                                accountId = accountId,
                                deviceName = o.optString("device_name"),
                                platform = o.optString("platform", "android"),
                                lastSeenAt = o.optLong("last_seen_at", 0L),
                                revokedAt = if (o.isNull("revoked_at")) null
                                    else o.optLong("revoked_at"),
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
