package com.example.core.account

import android.content.Context
import com.example.core.crypto.CryptoEngine
import com.example.core.crypto.WrappedKey
import com.example.core.util.AppError
import com.example.core.util.AppResult
import com.example.core.util.PersianFormat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Fully functional LOCAL / MOCK backend stored in a separate JSON file on the device.
 *
 * Proves every single account, admin, 30-day single-use invite, recovery-key, device revocation,
 * sign-out-everywhere, and ciphertext-only sync flow offline before any Supabase project exists.
 *
 * NEVER stores readable financial data, notes, vault secrets, passwords, or PINs.
 */
class LocalMockBackend(
    storageDir: File,
    private val kdfIterations: Int = 40_000,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) : AuthPort, AccountAdminPort, RemoteStorePort, RealtimePort, DeviceSessionPort {

    constructor(context: Context) : this(File(context.filesDir, "mock_remote_store"))

    private val mutex = Mutex()
    private val storeFile = File(storageDir.apply { mkdirs() }, "locket_mock_remote_v1.json")
    private val changesFlow = MutableSharedFlow<EncryptedEnvelope>(extraBufferCapacity = 32)
    private var realtimeActive = false

    private val profiles = linkedMapOf<String, AccountProfile>()
    private val passwordHashes = linkedMapOf<String, Pair<String, String>>() // id -> (saltB64, hashB64)
    private val keyBundles = linkedMapOf<String, AccountKeyBundle>()
    private val invites = linkedMapOf<String, InviteRecord>()
    private val devices = linkedMapOf<String, DeviceSession>()
    private val envelopes = linkedMapOf<String, EncryptedEnvelope>() // key = accountId|type|recordId
    private var nextSeq: Long = 1L

    /** Non-null if the mock remote store file on disk was unreadable/corrupted and quarantined (I04). */
    @Volatile var lastLoadErrorFa: String? = null
        private set

    override val isCloudConnected: Boolean = false

    init {
        loadFromDisk()
    }

    override suspend fun hasAnyAccount(): Boolean = mutex.withLock { profiles.isNotEmpty() }

    override suspend fun register(
        email: String,
        password: String,
        displayName: String,
        inviteCode: String?,
        deviceName: String
    ): AppResult<Pair<AuthSession, String>> = mutex.withLock {
        val cleanEmail = email.trim().lowercase()
        val cleanName = displayName.trim()
        if (!cleanEmail.contains("@") || cleanEmail.length < 5) {
            return@withLock AppResult.Err(AppError.Validation("لطفاً ایمیل معتبر وارد کنید."))
        }
        if (password.length < 8) {
            return@withLock AppResult.Err(AppError.Validation("رمز عبور باید حداقل ۸ نویسه باشد."))
        }
        if (cleanName.isEmpty()) {
            return@withLock AppResult.Err(AppError.Validation("لطفاً نام نمایشی خود را وارد کنید."))
        }
        if (profiles.values.any { it.email == cleanEmail }) {
            return@withLock AppResult.Err(AppError.EmailAlreadyExists)
        }

        val now = clockMillis()
        val isFirstAccount = profiles.isEmpty()
        var matchedInvite: InviteRecord? = null
        if (!isFirstAccount) {
            val code = inviteCode?.trim().orEmpty()
            if (code.isEmpty()) return@withLock AppResult.Err(AppError.InviteRequired)
            val hash = CryptoEngine.sha256Hex(code.uppercase())
            matchedInvite = invites.values.firstOrNull {
                it.codeHash == hash &&
                    it.invitedEmail.lowercase() == cleanEmail &&
                    it.isUsable(now)
            } ?: return@withLock AppResult.Err(AppError.InviteInvalidOrExpired)
        }

        val accountId = UUID.randomUUID().toString()
        val profile = AccountProfile(
            id = accountId,
            email = cleanEmail,
            displayName = cleanName,
            avatarInitial = PersianFormat.initialOf(cleanName),
            role = if (isFirstAccount) AccountRole.MAIN_ADMIN else AccountRole.MEMBER,
            emailVerified = false,
            createdAt = now,
            updatedAt = now
        )
        val pwSalt = CryptoEngine.generateRandomBytes(16)
        val pwHash = CryptoEngine.hashSecret(password, pwSalt, kdfIterations)
        val dek = CryptoEngine.generateDek()
        val recoveryKey = CryptoEngine.generateRecoveryKey()
        val pwWrap = CryptoEngine.wrapDekWithSecret(dek, password, kdfIterations)
        val recWrap = CryptoEngine.wrapDekWithSecret(
            dek,
            CryptoEngine.normalizeRecoveryKey(recoveryKey),
            kdfIterations
        )

        val deviceId = UUID.randomUUID().toString()
        val device = DeviceSession(
            id = deviceId,
            accountId = accountId,
            deviceName = deviceName.ifBlank { "گوشی اندروید" },
            lastSeenAt = now,
            firstSeenAt = now,
            isCurrent = true
        )

        profiles[accountId] = profile
        passwordHashes[accountId] = CryptoEngine.b64Encode(pwSalt) to pwHash
        keyBundles[accountId] = AccountKeyBundle(accountId, pwWrap, recWrap, 1)
        devices[deviceId] = device
        matchedInvite?.let {
            invites[it.id] = it.copy(usedBy = accountId, usedAt = now)
        }
        persistToDisk()
        AppResult.Ok(AuthSession(profile, deviceId, dek) to recoveryKey)
    }

    override suspend fun signIn(
        email: String,
        password: String,
        deviceName: String
    ): AppResult<AuthSession> = mutex.withLock {
        val cleanEmail = email.trim().lowercase()
        val profile = profiles.values.firstOrNull { it.email == cleanEmail }
            ?: return@withLock AppResult.Err(AppError.WrongCredentials)
        val (saltB64, storedHash) = passwordHashes[profile.id]
            ?: return@withLock AppResult.Err(AppError.WrongCredentials)
        val computed = CryptoEngine.hashSecret(password, CryptoEngine.b64Decode(saltB64), kdfIterations)
        if (!CryptoEngine.constantTimeEquals(storedHash, computed)) {
            return@withLock AppResult.Err(AppError.WrongCredentials)
        }
        val bundle = keyBundles[profile.id]
            ?: return@withLock AppResult.Err(AppError.EncryptionFailed)
        val dekResult = CryptoEngine.unwrapDekWithSecret(bundle.passwordWrap, password)
        val dek = dekResult.getOrNull() ?: return@withLock AppResult.Err(AppError.EncryptionFailed)

        val now = clockMillis()
        val deviceId = UUID.randomUUID().toString()
        devices[deviceId] = DeviceSession(
            id = deviceId,
            accountId = profile.id,
            deviceName = deviceName.ifBlank { "گوشی اندروید" },
            lastSeenAt = now,
            firstSeenAt = now,
            isCurrent = true
        )
        persistToDisk()
        AppResult.Ok(AuthSession(profile, deviceId, dek))
    }

    override suspend fun regenerateRecoveryKey(
        accountId: String,
        dek: ByteArray
    ): AppResult<String> = mutex.withLock {
        val bundle = keyBundles[accountId]
            ?: return@withLock AppResult.Err(AppError.AccountNotFound)
        // Caller is an authenticated session holding the DEK from password
        // unwrap in signIn. Guard the size so a truncated key can never
        // replace a good recovery wrap.
        if (dek.size != 32) {
            return@withLock AppResult.Err(AppError.EncryptionFailed)
        }
        val recoveryKey = CryptoEngine.generateRecoveryKey()
        val recWrap = CryptoEngine.wrapDekWithSecret(
            dek,
            CryptoEngine.normalizeRecoveryKey(recoveryKey),
            kdfIterations
        )
        keyBundles[accountId] = bundle.copy(
            recoveryWrap = recWrap,
            keyVersion = bundle.keyVersion + 1
        )
        persistToDisk()
        AppResult.Ok(recoveryKey)
    }

    override suspend fun changePassword(
        accountId: String,
        currentPassword: String,
        newPassword: String
    ): AppResult<Unit> = mutex.withLock {
        if (newPassword.length < 8) {
            return@withLock AppResult.Err(AppError.Validation("رمز عبور جدید باید حداقل ۸ نویسه باشد."))
        }
        val (saltB64, storedHash) = passwordHashes[accountId]
            ?: return@withLock AppResult.Err(AppError.AccountNotFound)
        val computed = CryptoEngine.hashSecret(currentPassword, CryptoEngine.b64Decode(saltB64), kdfIterations)
        if (!CryptoEngine.constantTimeEquals(storedHash, computed)) {
            return@withLock AppResult.Err(AppError.WrongCurrentPassword)
        }
        val bundle = keyBundles[accountId] ?: return@withLock AppResult.Err(AppError.EncryptionFailed)
        val dek = CryptoEngine.unwrapDekWithSecret(bundle.passwordWrap, currentPassword).getOrNull()
            ?: return@withLock AppResult.Err(AppError.EncryptionFailed)

        val newSalt = CryptoEngine.generateRandomBytes(16)
        val newHash = CryptoEngine.hashSecret(newPassword, newSalt, kdfIterations)
        val newPwWrap = CryptoEngine.wrapDekWithSecret(dek, newPassword, kdfIterations)
        passwordHashes[accountId] = CryptoEngine.b64Encode(newSalt) to newHash
        keyBundles[accountId] = bundle.copy(passwordWrap = newPwWrap, keyVersion = bundle.keyVersion + 1)
        dek.fill(0)
        persistToDisk()
        AppResult.Ok(Unit)
    }

    override suspend fun resetPasswordWithRecoveryKey(
        email: String,
        recoveryKey: String,
        newPassword: String
    ): AppResult<AuthSession> = mutex.withLock {
        if (newPassword.length < 8) {
            return@withLock AppResult.Err(AppError.Validation("رمز عبور جدید باید حداقل ۸ نویسه باشد."))
        }
        val cleanEmail = email.trim().lowercase()
        val profile = profiles.values.firstOrNull { it.email == cleanEmail }
            ?: return@withLock AppResult.Err(AppError.AccountNotFound)
        val bundle = keyBundles[profile.id] ?: return@withLock AppResult.Err(AppError.EncryptionFailed)
        val normalizedKey = CryptoEngine.normalizeRecoveryKey(recoveryKey)
        val dek = CryptoEngine.unwrapDekWithSecret(bundle.recoveryWrap, normalizedKey).getOrNull()
            ?: return@withLock AppResult.Err(AppError.WrongRecoveryKey)

        val newSalt = CryptoEngine.generateRandomBytes(16)
        val newHash = CryptoEngine.hashSecret(newPassword, newSalt, kdfIterations)
        val newPwWrap = CryptoEngine.wrapDekWithSecret(dek, newPassword, kdfIterations)
        passwordHashes[profile.id] = CryptoEngine.b64Encode(newSalt) to newHash
        keyBundles[profile.id] = bundle.copy(passwordWrap = newPwWrap, keyVersion = bundle.keyVersion + 1)
        val now = clockMillis()
        val deviceId = UUID.randomUUID().toString()
        devices[deviceId] = DeviceSession(
            id = deviceId,
            accountId = profile.id,
            deviceName = "گوشی بازیابی‌شده",
            lastSeenAt = now,
            firstSeenAt = now,
            isCurrent = true
        )
        persistToDisk()
        AppResult.Ok(AuthSession(profile, deviceId, dek))
    }

    override suspend fun requestEmailVerification(accountId: String): AppResult<Unit> =
        AppResult.Err(AppError.ServerNotConfigured)

    override suspend fun requestEmailPasswordReset(email: String): AppResult<Unit> =
        AppResult.Err(AppError.ServerNotConfigured)

    override suspend fun signOut(accountId: String, deviceId: String): AppResult<Unit> =
        AppResult.Ok(Unit)

    override suspend fun getProfile(accountId: String): AppResult<AccountProfile> = mutex.withLock {
        profiles[accountId]?.let { AppResult.Ok(it) } ?: AppResult.Err(AppError.AccountNotFound)
    }

    override suspend fun updateProfile(accountId: String, displayName: String): AppResult<AccountProfile> = mutex.withLock {
        val current = profiles[accountId] ?: return@withLock AppResult.Err(AppError.AccountNotFound)
        val clean = displayName.trim()
        if (clean.isEmpty()) return@withLock AppResult.Err(AppError.Validation("نام نمایشی نمی‌تواند خالی باشد."))
        val updated = current.copy(
            displayName = clean,
            avatarInitial = PersianFormat.initialOf(clean),
            updatedAt = clockMillis()
        )
        profiles[accountId] = updated
        persistToDisk()
        AppResult.Ok(updated)
    }

    override suspend fun createInvite(adminAccountId: String, invitedEmail: String): AppResult<CreatedInvite> = mutex.withLock {
        val admin = profiles[adminAccountId] ?: return@withLock AppResult.Err(AppError.AccountNotFound)
        if (admin.role != AccountRole.MAIN_ADMIN) return@withLock AppResult.Err(AppError.AdminOnly)
        val cleanEmail = invitedEmail.trim().lowercase()
        if (!cleanEmail.contains("@")) return@withLock AppResult.Err(AppError.Validation("ایمیل دعوت‌شده معتبر نیست."))

        val now = clockMillis()
        val rawCode = "LCK-" + (0 until 8).map {
            "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"[CryptoEngine.generateRandomBytes(1)[0].toInt().and(0x1F)]
        }.joinToString("")
        val record = InviteRecord(
            id = UUID.randomUUID().toString(),
            invitedEmail = cleanEmail,
            codeHash = CryptoEngine.sha256Hex(rawCode.uppercase()),
            createdBy = adminAccountId,
            expiresAt = now + THIRTY_DAYS_MS,
            createdAt = now
        )
        invites[record.id] = record
        persistToDisk()
        AppResult.Ok(CreatedInvite(record, rawCode))
    }

    override suspend fun listInvites(adminAccountId: String): AppResult<List<InviteRecord>> = mutex.withLock {
        val admin = profiles[adminAccountId] ?: return@withLock AppResult.Err(AppError.AccountNotFound)
        if (admin.role != AccountRole.MAIN_ADMIN) return@withLock AppResult.Err(AppError.AdminOnly)
        AppResult.Ok(invites.values.sortedByDescending { it.createdAt })
    }

    override suspend fun revokeInvite(adminAccountId: String, inviteId: String): AppResult<Unit> = mutex.withLock {
        val admin = profiles[adminAccountId] ?: return@withLock AppResult.Err(AppError.AccountNotFound)
        if (admin.role != AccountRole.MAIN_ADMIN) return@withLock AppResult.Err(AppError.AdminOnly)
        val invite = invites[inviteId] ?: return@withLock AppResult.Err(AppError.InviteInvalidOrExpired)
        invites[inviteId] = invite.copy(revokedAt = clockMillis())
        persistToDisk()
        AppResult.Ok(Unit)
    }

    override suspend fun pushBatchTyped(
        accountId: String,
        deviceId: String,
        envelopes: List<EncryptedEnvelope>
    ): AppResult<List<PushRowResult>> = mutex.withLock {
        val device = devices[deviceId]
        if (device != null && (device.accountId != accountId || device.revokedAt != null)) {
            return@withLock AppResult.Err(AppError.DeviceRevoked)
        }
        val results = mutableListOf<PushRowResult>()
        for (incoming in envelopes) {
            if (incoming.accountId != accountId) continue
            val key = "${incoming.accountId}|${incoming.recordType}|${incoming.recordId}"
            val existing = this.envelopes[key]
            val isExactRewrite = existing != null &&
                incoming.version == existing.version &&
                incoming.ciphertextBase64 == existing.ciphertextBase64 &&
                incoming.ivBase64 == existing.ivBase64 &&
                incoming.deleted == existing.deleted &&
                incoming.updatedAt == existing.updatedAt
            if (existing != null && !isExactRewrite &&
                (incoming.version < existing.version || incoming.version == existing.version)
            ) {
                results.add(
                    PushRowResult.Superseded(
                        incoming,
                        "نسخه جدیدتری از این رکورد روی سرور وجود دارد."
                    )
                )
                continue
            }
            val stored = incoming.copy(serverSeq = nextSeq++)
            this.envelopes[key] = stored
            results.add(PushRowResult.Accepted(incoming, stored))
            if (realtimeActive) changesFlow.tryEmit(stored)
        }
        device?.let { devices[deviceId] = it.copy(lastSeenAt = clockMillis()) }
        persistToDisk()
        AppResult.Ok(results)
    }

    override suspend fun pushBatch(
        accountId: String,
        deviceId: String,
        envelopes: List<EncryptedEnvelope>
    ): AppResult<List<EncryptedEnvelope>> = mutex.withLock {
        val device = devices[deviceId]
        if (device != null && (device.accountId != accountId || device.revokedAt != null)) {
            return@withLock AppResult.Err(AppError.DeviceRevoked)
        }
        val accepted = mutableListOf<EncryptedEnvelope>()
        for (incoming in envelopes) {
            if (incoming.accountId != accountId) continue
            val key = "${incoming.accountId}|${incoming.recordType}|${incoming.recordId}"
            val existing = this.envelopes[key]
            val winner = resolveDeterministicWinner(existing, incoming)
            val stored = if (existing == null || winner !== existing) {
                winner.copy(serverSeq = nextSeq++)
            } else {
                existing
            }
            this.envelopes[key] = stored
            accepted.add(stored)
            if (realtimeActive) changesFlow.tryEmit(stored)
        }
        device?.let { devices[deviceId] = it.copy(lastSeenAt = clockMillis()) }
        persistToDisk()
        AppResult.Ok(accepted)
    }

    override suspend fun pullSince(
        accountId: String,
        deviceId: String,
        sinceUpdatedAt: Long
    ): AppResult<List<EncryptedEnvelope>> = mutex.withLock {
        val device = devices[deviceId]
        if (device != null && (device.accountId != accountId || device.revokedAt != null)) {
            return@withLock AppResult.Err(AppError.DeviceRevoked)
        }
        val items = envelopes.values
            .filter { it.accountId == accountId && it.updatedAt > sinceUpdatedAt }
            .sortedBy { it.updatedAt }
        AppResult.Ok(items)
    }

    override suspend fun pullSinceSeq(
        accountId: String,
        deviceId: String,
        sinceSeq: Long,
        limit: Int
    ): AppResult<List<EncryptedEnvelope>> = mutex.withLock {
        val device = devices[deviceId]
        if (device != null && (device.accountId != accountId || device.revokedAt != null)) {
            return@withLock AppResult.Err(AppError.DeviceRevoked)
        }
        val items = envelopes.values
            .filter { it.accountId == accountId && it.serverSeq > sinceSeq }
            .sortedBy { it.serverSeq }
            .take(limit.coerceAtLeast(1))
        AppResult.Ok(items)
    }

    override suspend fun inspectRawStoredEnvelopes(accountId: String): List<EncryptedEnvelope> = mutex.withLock {
        envelopes.values.filter { it.accountId == accountId }
    }

    override fun observeChanges(accountId: String): Flow<EncryptedEnvelope> = changesFlow.asSharedFlow()
    override fun startForeground() { realtimeActive = true }
    override fun stop() { realtimeActive = false }

    override suspend fun listDevices(accountId: String, currentDeviceId: String): AppResult<List<DeviceSession>> = mutex.withLock {
        AppResult.Ok(
            devices.values
                .filter { it.accountId == accountId }
                .map { it.copy(isCurrent = it.id == currentDeviceId) }
                .sortedByDescending { it.lastSeenAt }
        )
    }

    override suspend fun renameDevice(accountId: String, deviceId: String, newName: String): AppResult<Unit> = mutex.withLock {
        val d = devices[deviceId] ?: return@withLock AppResult.Err(AppError.Validation("دستگاه یافت نشد."))
        if (d.accountId != accountId) return@withLock AppResult.Err(AppError.Unauthorized)
        val clean = newName.trim()
        if (clean.isEmpty()) return@withLock AppResult.Err(AppError.Validation("نام دستگاه نمی‌تواند خالی باشد."))
        devices[deviceId] = d.copy(deviceName = clean)
        persistToDisk()
        AppResult.Ok(Unit)
    }

    override suspend fun revokeDevice(accountId: String, deviceId: String): AppResult<Unit> = mutex.withLock {
        val d = devices[deviceId] ?: return@withLock AppResult.Err(AppError.Validation("دستگاه یافت نشد."))
        if (d.accountId != accountId) return@withLock AppResult.Err(AppError.Unauthorized)
        devices[deviceId] = d.copy(revokedAt = clockMillis())
        persistToDisk()
        AppResult.Ok(Unit)
    }

    override suspend fun signOutEverywhere(accountId: String, keepDeviceId: String?): AppResult<Unit> = mutex.withLock {
        val now = clockMillis()
        devices.entries.forEach { (id, d) ->
            if (d.accountId == accountId && id != keepDeviceId && d.revokedAt == null) {
                devices[id] = d.copy(revokedAt = now)
            }
        }
        persistToDisk()
        AppResult.Ok(Unit)
    }

    override suspend fun isDeviceRevoked(accountId: String, deviceId: String): Boolean = mutex.withLock {
        val d = devices[deviceId] ?: return@withLock false
        d.accountId == accountId && d.revokedAt != null
    }

    private fun persistToDisk() {
        val root = JSONObject()
        val pArr = JSONArray()
        profiles.values.forEach { p ->
            pArr.put(JSONObject().apply {
                put("id", p.id); put("email", p.email); put("displayName", p.displayName)
                put("avatarInitial", p.avatarInitial); put("role", p.role.name)
                put("emailVerified", p.emailVerified); put("createdAt", p.createdAt); put("updatedAt", p.updatedAt)
            })
        }
        root.put("profiles", pArr)

        val pwObj = JSONObject()
        passwordHashes.forEach { (id, pair) ->
            pwObj.put(id, JSONObject().put("salt", pair.first).put("hash", pair.second))
        }
        root.put("pwHashes", pwObj)

        val kbArr = JSONArray()
        keyBundles.values.forEach { kb ->
            kbArr.put(JSONObject().apply {
                put("accountId", kb.accountId)
                put("keyVersion", kb.keyVersion)
                put("pwWrap", wrapToJson(kb.passwordWrap))
                put("recWrap", wrapToJson(kb.recoveryWrap))
            })
        }
        root.put("keyBundles", kbArr)

        val iArr = JSONArray()
        invites.values.forEach { inv ->
            iArr.put(JSONObject().apply {
                put("id", inv.id); put("invitedEmail", inv.invitedEmail)
                put("codeHash", inv.codeHash); put("createdBy", inv.createdBy)
                put("expiresAt", inv.expiresAt); put("createdAt", inv.createdAt)
                inv.usedBy?.let { put("usedBy", it) }
                inv.usedAt?.let { put("usedAt", it) }
                inv.revokedAt?.let { put("revokedAt", it) }
            })
        }
        root.put("invites", iArr)

        val dArr = JSONArray()
        devices.values.forEach { d ->
            dArr.put(JSONObject().apply {
                put("id", d.id); put("accountId", d.accountId); put("deviceName", d.deviceName)
                put("platform", d.platform); put("lastSeenAt", d.lastSeenAt)
                put("firstSeenAt", d.firstSeenAt)
                d.revokedAt?.let { put("revokedAt", it) }
            })
        }
        root.put("devices", dArr)

        val eArr = JSONArray()
        envelopes.values.forEach { e ->
            eArr.put(JSONObject().apply {
                put("accountId", e.accountId); put("recordType", e.recordType); put("recordId", e.recordId)
                put("ct", e.ciphertextBase64); put("iv", e.ivBase64)
                put("version", e.version); put("updatedAt", e.updatedAt)
                put("deleted", e.deleted); put("originDeviceId", e.originDeviceId)
                put("serverSeq", e.serverSeq)
            })
        }
        root.put("envelopes", eArr)
        root.put("nextSeq", nextSeq)

        // I04: Atomic temp-file write + rename so crashes never leave half-written JSON
        val tmp = File(storeFile.parentFile, "${storeFile.name}.tmp")
        java.io.FileOutputStream(tmp).use { out ->
            out.write(root.toString().toByteArray(Charsets.UTF_8))
            out.flush()
            runCatching { out.fd.sync() }
        }
        if (storeFile.exists() && !tmp.renameTo(storeFile)) {
            storeFile.delete()
            if (!tmp.renameTo(storeFile)) {
                tmp.copyTo(storeFile, overwrite = true)
                tmp.delete()
            }
        } else if (!storeFile.exists()) {
            tmp.renameTo(storeFile)
        }
    }

    private fun loadFromDisk() {
        if (!storeFile.exists()) return
        try {
            val root = JSONObject(storeFile.readText(Charsets.UTF_8))
            nextSeq = root.optLong("nextSeq", 1L).coerceAtLeast(1L)
            root.optJSONArray("profiles")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val p = AccountProfile(
                        id = o.getString("id"),
                        email = o.getString("email"),
                        displayName = o.getString("displayName"),
                        avatarInitial = o.getString("avatarInitial"),
                        role = AccountRole.valueOf(o.getString("role")),
                        emailVerified = o.optBoolean("emailVerified", false),
                        createdAt = o.getLong("createdAt"),
                        updatedAt = o.getLong("updatedAt")
                    )
                    profiles[p.id] = p
                }
            }
            root.optJSONObject("pwHashes")?.let { obj ->
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.getJSONObject(k)
                    passwordHashes[k] = v.getString("salt") to v.getString("hash")
                }
            }
            root.optJSONArray("keyBundles")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val kb = AccountKeyBundle(
                        accountId = o.getString("accountId"),
                        passwordWrap = jsonToWrap(o.getJSONObject("pwWrap")),
                        recoveryWrap = jsonToWrap(o.getJSONObject("recWrap")),
                        keyVersion = o.optInt("keyVersion", 1)
                    )
                    keyBundles[kb.accountId] = kb
                }
            }
            root.optJSONArray("invites")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val inv = InviteRecord(
                        id = o.getString("id"),
                        invitedEmail = o.getString("invitedEmail"),
                        codeHash = o.getString("codeHash"),
                        createdBy = o.getString("createdBy"),
                        expiresAt = o.getLong("expiresAt"),
                        usedBy = if (o.has("usedBy")) o.getString("usedBy") else null,
                        usedAt = if (o.has("usedAt")) o.getLong("usedAt") else null,
                        revokedAt = if (o.has("revokedAt")) o.getLong("revokedAt") else null,
                        createdAt = o.getLong("createdAt")
                    )
                    invites[inv.id] = inv
                }
            }
            root.optJSONArray("devices")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val lastSeen = o.getLong("lastSeenAt")
                    val d = DeviceSession(
                        id = o.getString("id"),
                        accountId = o.getString("accountId"),
                        deviceName = o.getString("deviceName"),
                        platform = o.optString("platform", "android"),
                        lastSeenAt = lastSeen,
                        firstSeenAt = o.optLong("firstSeenAt", lastSeen),
                        revokedAt = if (o.has("revokedAt")) o.getLong("revokedAt") else null
                    )
                    devices[d.id] = d
                }
            }
            root.optJSONArray("envelopes")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val e = EncryptedEnvelope(
                        accountId = o.getString("accountId"),
                        recordType = o.getString("recordType"),
                        recordId = o.getString("recordId"),
                        ciphertextBase64 = o.getString("ct"),
                        ivBase64 = o.getString("iv"),
                        version = o.getLong("version"),
                        updatedAt = o.getLong("updatedAt"),
                        deleted = o.getBoolean("deleted"),
                        originDeviceId = o.getString("originDeviceId"),
                        serverSeq = o.optLong("serverSeq", nextSeq++)
                    )
                    envelopes["${e.accountId}|${e.recordType}|${e.recordId}"] = e
                    if (e.serverSeq >= nextSeq) nextSeq = e.serverSeq + 1L
                }
            }
        } catch (t: Throwable) {
            // I04: Quarantine corrupted file loudly instead of silently pretending it was empty
            val backup = File(storeFile.parentFile, "${storeFile.name}.corrupt-${clockMillis()}")
            runCatching { storeFile.renameTo(backup) }
            com.example.core.util.SafeLogger.e("LocalMockBackend", "Corrupt mock store quarantined", t.javaClass.simpleName)
            lastLoadErrorFa = "فایل مخزن محلی آزمایشی آسیب‌دیده بود و در قرنطینه جداگانه نگه‌داری شد."
        }
    }

    private fun wrapToJson(w: WrappedKey): JSONObject = JSONObject().apply {
        put("wrapped", w.wrappedBase64); put("iv", w.ivBase64)
        put("salt", w.saltBase64); put("iter", w.iterations)
    }

    private fun jsonToWrap(o: JSONObject): WrappedKey = WrappedKey(
        wrappedBase64 = o.getString("wrapped"),
        ivBase64 = o.getString("iv"),
        saltBase64 = o.getString("salt"),
        iterations = o.getInt("iter")
    )

    companion object {
        const val THIRTY_DAYS_MS = 30L * 24L * 60L * 60L * 1000L

        /**
         * Deterministic conflict resolution:
         * 1. Higher version number always wins.
         * 2. Deletes NEVER resurrect older versions (if versions equal, deleted wins).
         * 3. Otherwise newer updatedAt wins; ties broken deterministically by originDeviceId.
         */
        fun resolveDeterministicWinner(
            existing: EncryptedEnvelope?,
            incoming: EncryptedEnvelope
        ): EncryptedEnvelope {
            if (existing == null) return incoming
            if (incoming.version > existing.version) return incoming
            if (existing.version > incoming.version) return existing
            if (incoming.deleted && !existing.deleted) return incoming
            if (existing.deleted && !incoming.deleted) return existing
            if (incoming.updatedAt > existing.updatedAt) return incoming
            if (existing.updatedAt > incoming.updatedAt) return existing
            return if (incoming.originDeviceId >= existing.originDeviceId) incoming else existing
        }
    }
}
