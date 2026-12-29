package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.account.EncryptedEnvelope
import com.example.core.account.PushRowResult
import com.example.core.account.RemoteStorePort
import com.example.core.account.SupabaseBackend
import com.example.core.account.SupabaseSessionStore
import com.example.core.account.SupabaseTransport
import com.example.core.account.UrlConnectionTransport
import com.example.core.backup.EncryptedBackupManager
import com.example.core.crypto.CryptoEngine
import com.example.core.crypto.InMemoryKeystoreProvider
import com.example.core.data.LocketDatabase
import com.example.core.sync.InMemorySyncOutboxStore
import com.example.core.sync.PlainSyncRecord
import com.example.core.sync.RoomSyncOutboxStore
import com.example.core.sync.SyncEngine
import com.example.core.util.AppResult
import com.example.modules.accounting.LockedSmsSpool
import com.example.modules.accounting.RawSmsInput
import com.example.modules.vault.PasswordGenerator
import com.example.modules.vault.TotpAlgorithm
import com.example.modules.vault.TotpConfig
import com.example.modules.vault.TotpEngine
import com.example.modules.vault.VaultRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID

/**
 * Stage-2 technical/sync/security audit fixes: single-flight sync,
 * version-guarded outbox, unknown-type quarantine, key-wrap
 * representation checks, insert-only registration wrap, HTTP body caps,
 * KDF bounds, clipboard clear-only-if-same, TOTP strictness, password
 * classes, spool cap/TTL, backup DEK copy.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Stage2TechnicalSyncSecurityTest {

    private val uid = "11111111-1111-1111-1111-111111111111"
    private val deviceId = "dddddddd-dddd-dddd-dddd-dddddddddddd"

    private class MemoryStore : SupabaseSessionStore {
        var value: String? = null
        override fun load(): String? = value
        override fun save(json: String?) {
            value = json
        }
    }

    private data class Call(
        val method: String,
        val url: String,
        val body: String?,
        val headers: Map<String, String>
    )

    private class FakeTransport(
        val handler: (Call) -> SupabaseTransport.Response
    ) : SupabaseTransport {
        val calls = mutableListOf<Call>()
        override fun request(
            method: String,
            url: String,
            headers: Map<String, String>,
            body: String?
        ): SupabaseTransport.Response {
            val call = Call(method, url, body, headers)
            calls.add(call)
            return handler(call)
        }
    }

    private fun backend(transport: FakeTransport) = SupabaseBackend(
        projectUrl = "https://example.supabase.co",
        anonKey = "anon-key",
        transport = transport,
        sessionStore = MemoryStore(),
        kdfIterations = 10_000
    )

    private fun authBody(): String = JSONObject()
        .put("access_token", "access-token")
        .put("refresh_token", "refresh-token")
        .put("expires_in", 3600)
        .put("user", JSONObject().put("id", uid).put("email", "owner@example.test"))
        .toString()

    private fun profileBody(): String = JSONArray().put(
        JSONObject()
            .put("id", uid).put("email", "owner@example.test")
            .put("display_name", "مالک").put("avatar_initial", "م")
            .put("role", "main_admin").put("created_at", 1000L).put("updated_at", 1000L)
    ).toString()

    private fun deviceBody(): String =
        JSONObject().put("id", deviceId).put("account_id", uid).toString()

    private fun wrapRowJson(dek: ByteArray, password: String): JSONObject {
        val pw = CryptoEngine.wrapDekWithSecret(
            dek, CryptoEngine.deriveDekWrappingSecret(password), 10_000
        )
        val rec = CryptoEngine.wrapDekWithSecret(dek, "RECOVERYKEY", 10_000)
        return JSONObject()
            .put("account_id", uid)
            .put("password_wrapped_dek", pw.wrappedBase64)
            .put("password_kdf_salt", pw.saltBase64)
            .put("password_kdf_iterations", pw.iterations)
            .put("password_wrap_iv", pw.ivBase64)
            .put("recovery_wrapped_dek", rec.wrappedBase64)
            .put("recovery_kdf_salt", rec.saltBase64)
            .put("recovery_kdf_iterations", rec.iterations)
            .put("recovery_wrap_iv", rec.ivBase64)
            .put("key_version", 1)
    }

    // ---- sync single-flight ----

    @Test
    fun `syncOnce is single flight`() = runBlocking {
        val pushStarted = CompletableDeferred<Unit>()
        val releasePush = CompletableDeferred<Unit>()
        var pushCalls = 0
        val remote = object : RemoteStorePort {
            override suspend fun pushBatch(
                accountId: String,
                deviceId: String,
                envelopes: List<EncryptedEnvelope>
            ): AppResult<List<EncryptedEnvelope>> = AppResult.Ok(envelopes)

            override suspend fun pushBatchTyped(
                accountId: String,
                deviceId: String,
                envelopes: List<EncryptedEnvelope>
            ): AppResult<List<PushRowResult>> {
                pushCalls++
                pushStarted.complete(Unit)
                releasePush.await()
                return AppResult.Ok(envelopes.map { PushRowResult.Accepted(it, it) })
            }

            override suspend fun pullSince(
                accountId: String,
                deviceId: String,
                sinceUpdatedAt: Long
            ): AppResult<List<EncryptedEnvelope>> = AppResult.Ok(emptyList())

            override suspend fun inspectRawStoredEnvelopes(
                accountId: String
            ): List<EncryptedEnvelope> = emptyList()
        }
        val outbox = InMemorySyncOutboxStore()
        val engine = SyncEngine(remote, isCloudConfigured = true, outboxStore = outbox)
        val dek = CryptoEngine.generateDek()
        engine.enqueueEncrypted(
            PlainSyncRecord(uid, "note", "n1", """{"id":"n1"}""", 1L, 1000L), dek, deviceId
        )
        val first = async {
            engine.syncOnce(uid, deviceId, dek, isOnWifi = true, wifiOnly = false, force = true)
        }
        withTimeout(5_000) { pushStarted.await() }
        val second = withTimeout(5_000) {
            engine.syncOnce(uid, deviceId, dek, isOnWifi = true, wifiOnly = false, force = true)
        }
        assertTrue("second concurrent cycle must be coalesced", second.alreadyRunning)
        releasePush.complete(Unit)
        val firstResult = withTimeout(5_000) { first.await() }
        assertFalse(firstResult.alreadyRunning)
        assertEquals(1, pushCalls)
        assertEquals(1, firstResult.pushedCount)
    }

    // ---- outbox version guard ----

    @Test
    fun `outbox upsert never lets stale envelope overwrite newer`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = LocketDatabase.buildForTests(context, "stage2_outbox_${UUID.randomUUID()}.db")
        try {
            val store = RoomSyncOutboxStore { db.syncDao() }
            fun env(version: Long, updatedAt: Long, ct: String) = EncryptedEnvelope(
                uid, "note", "n1", ct, "aXY=", version, updatedAt, false, deviceId
            )
            store.upsertOutbox(env(2L, 2000L, "newer"), 1L)
            store.upsertOutbox(env(1L, 3000L, "stale-version"), 2L)
            store.upsertOutbox(env(2L, 1500L, "same-version-older"), 3L)
            var batch = store.getOutboxBatch(uid, 10)
            assertEquals(1, batch.size)
            assertEquals("newer", batch[0].ciphertextBase64)
            // A genuinely newer envelope still replaces.
            store.upsertOutbox(env(3L, 1000L, "v3"), 4L)
            batch = store.getOutboxBatch(uid, 10)
            assertEquals("v3", batch[0].ciphertextBase64)
        } finally {
            db.close()
        }
        // In-memory store follows the same guard.
        val mem = InMemorySyncOutboxStore()
        mem.upsertOutbox(EncryptedEnvelope(uid, "note", "x", "v2", "aXY=", 2L, 2L, false, deviceId), 1L)
        mem.upsertOutbox(EncryptedEnvelope(uid, "note", "x", "v1", "aXY=", 1L, 9L, false, deviceId), 2L)
        assertEquals("v2", mem.getOutboxBatch(uid, 10)[0].ciphertextBase64)
    }

    // ---- unknown sync types quarantine, not drop ----

    @Test
    fun `unknown pulled record type is quarantined and cursor clamped`() = runTest {
        val dek = CryptoEngine.generateDek()
        fun envelope(type: String, id: String, seq: Long): EncryptedEnvelope {
            val payload = CryptoEngine.encryptString("""{"id":"$id"}""", dek)
            return EncryptedEnvelope(
                uid, type, id, payload.ciphertextBase64, payload.ivBase64,
                1L, 1000L + seq, false, deviceId, serverSeq = seq
            )
        }
        val remote = object : RemoteStorePort {
            override suspend fun pushBatch(
                accountId: String,
                deviceId: String,
                envelopes: List<EncryptedEnvelope>
            ): AppResult<List<EncryptedEnvelope>> = AppResult.Ok(envelopes)

            override suspend fun pullSince(
                accountId: String,
                deviceId: String,
                sinceUpdatedAt: Long
            ): AppResult<List<EncryptedEnvelope>> = AppResult.Ok(emptyList())

            override suspend fun pullSinceSeq(
                accountId: String,
                deviceId: String,
                sinceSeq: Long,
                limit: Int
            ): AppResult<List<EncryptedEnvelope>> = AppResult.Ok(
                listOf(
                    envelope("future_type_v9", "u1", 5L),
                    envelope("note", "n1", 6L)
                ).filter { it.serverSeq > sinceSeq }
            )

            override suspend fun inspectRawStoredEnvelopes(
                accountId: String
            ): List<EncryptedEnvelope> = emptyList()
        }
        val outbox = InMemorySyncOutboxStore()
        val engine = SyncEngine(remote, isCloudConfigured = true, outboxStore = outbox)
        val res = engine.syncOnce(uid, deviceId, dek, isOnWifi = true, wifiOnly = false, force = true)
        assertTrue(res.quarantined.any { it.recordType == "future_type_v9" && it.recordId == "u1" })
        assertEquals(listOf("n1"), res.pulledRecords.map { it.recordId })
        assertTrue(
            "cursor must not advance past unknown seq 5",
            engine.lastPulledSeq(uid) <= 4L
        )
        // Unknown local enqueue is quarantined too, never queued.
        val enq = engine.enqueueEncrypted(
            PlainSyncRecord(uid, "future_type_v9", "u2", "{}", 1L, 1000L), dek, deviceId
        )
        assertTrue(enq is AppResult.Err)
        assertEquals(0, outbox.countOutbox(uid))
    }

    // ---- key-wrap representation / insert-only registration ----

    @Test
    fun `registration conflict with foreign wrap fails, own lost-response row succeeds`() = runTest {
        // Foreign wrap row already exists -> registration must fail.
        val foreignDek = CryptoEngine.generateDek()
        val foreignRow = wrapRowJson(foreignDek, "password-123")
        val transportForeign = FakeTransport { call ->
            when {
                call.url.endsWith("/auth/v1/signup") ->
                    SupabaseTransport.Response(200, authBody())
                call.url.contains("/rpc/register_device") ->
                    SupabaseTransport.Response(200, deviceBody())
                call.url.contains("/rest/v1/profiles") ->
                    SupabaseTransport.Response(200, profileBody())
                call.method == "POST" && call.url.contains("/rest/v1/key_wraps") ->
                    SupabaseTransport.Response(409, """{"code":"23505"}""")
                call.method == "GET" && call.url.contains("/rest/v1/key_wraps") ->
                    SupabaseTransport.Response(200, JSONArray().put(foreignRow).toString())
                else -> SupabaseTransport.Response(404, "{}")
            }
        }
        val resForeign = backend(transportForeign).register(
            "owner@example.test", "password-123", "مالک", null, "Phone"
        )
        assertTrue(resForeign is AppResult.Err)
        val post = transportForeign.calls.first {
            it.method == "POST" && it.url.contains("/rest/v1/key_wraps")
        }
        assertEquals("return=representation", post.headers["Prefer"])

        // Our own row landed but the response was lost (409 on retry):
        // the stored row unwraps to the generated DEK, so accept.
        var postedRow: JSONObject? = null
        val transportOwn = FakeTransport { call ->
            when {
                call.url.endsWith("/auth/v1/signup") ->
                    SupabaseTransport.Response(200, authBody())
                call.url.contains("/rpc/register_device") ->
                    SupabaseTransport.Response(200, deviceBody())
                call.url.contains("/rest/v1/profiles") ->
                    SupabaseTransport.Response(200, profileBody())
                call.method == "POST" && call.url.contains("/rest/v1/key_wraps") -> {
                    postedRow = JSONObject(call.body!!)
                    SupabaseTransport.Response(409, """{"code":"23505"}""")
                }
                call.method == "GET" && call.url.contains("/rest/v1/key_wraps") ->
                    SupabaseTransport.Response(200, JSONArray().put(postedRow).toString())
                else -> SupabaseTransport.Response(404, "{}")
            }
        }
        val resOwn = backend(transportOwn).register(
            "owner@example.test", "password-123", "مالک", null, "Phone"
        )
        assertTrue(resOwn is AppResult.Ok)
    }

    @Test
    fun `key wrap patch matching zero rows is an error not a fake success`() = runTest {
        val dek = CryptoEngine.generateDek()
        val row = wrapRowJson(dek, "password-123")
        val transport = FakeTransport { call ->
            when {
                call.url.contains("grant_type=password") ->
                    SupabaseTransport.Response(200, authBody())
                call.url.contains("/rpc/register_device") ->
                    SupabaseTransport.Response(200, deviceBody())
                call.url.contains("/rest/v1/profiles") ->
                    SupabaseTransport.Response(200, profileBody())
                call.method == "GET" && call.url.contains("/rest/v1/key_wraps") ->
                    SupabaseTransport.Response(200, JSONArray().put(row).toString())
                call.method == "PATCH" && call.url.contains("/rest/v1/key_wraps") ->
                    // RLS matched nothing: 200 with empty representation.
                    SupabaseTransport.Response(200, "[]")
                else -> SupabaseTransport.Response(404, "{}")
            }
        }
        val b = backend(transport)
        assertTrue(b.signIn("owner@example.test", "password-123", "Phone") is AppResult.Ok)
        val regen = b.regenerateRecoveryKey(uid, dek)
        assertTrue("zero-row recovery patch must not hand out a dead key", regen is AppResult.Err)
        val patch = transport.calls.first { it.method == "PATCH" }
        assertEquals("return=representation", patch.headers["Prefer"])

        val change = b.changePassword(uid, "password-123", "new-password-456")
        assertTrue(change is AppResult.Err)
        assertTrue(
            "auth password must not change when wrap patch matched zero rows",
            transport.calls.none { it.method == "PUT" && it.url.endsWith("/auth/v1/user") }
        )
    }

    // ---- HTTP body caps ----

    @Test
    fun `http response body reader enforces cap`() {
        val ok = UrlConnectionTransport.readBoundedUtf8(
            ByteArrayInputStream("hello".toByteArray()), 16
        )
        assertEquals("hello", ok)
        try {
            UrlConnectionTransport.readBoundedUtf8(
                ByteArrayInputStream(ByteArray(1024) { 65 }), 16
            )
            fail("oversized body must throw")
        } catch (expected: UrlConnectionTransport.BodyTooLargeException) {
            // expected
        }
    }

    // ---- KDF bounds ----

    @Test
    fun `kdf parameters are bounded everywhere`() {
        val salt = ByteArray(16) { 1 }
        assertThrows(IllegalArgumentException::class.java) {
            CryptoEngine.deriveKey("secret", salt, CryptoEngine.MIN_KDF_ITERATIONS - 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CryptoEngine.deriveKey("secret", salt, CryptoEngine.MAX_KDF_ITERATIONS + 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CryptoEngine.deriveKey("secret", ByteArray(4), 10_000)
        }
        // Hostile stored wrap: unwrap fails fast instead of deriving forever.
        val dek = CryptoEngine.generateDek()
        val wrapped = CryptoEngine.wrapDekWithSecret(dek, "password-123", 10_000)
        val hostile = wrapped.copy(iterations = Int.MAX_VALUE)
        assertTrue(CryptoEngine.unwrapDekWithSecret(hostile, "password-123") is AppResult.Err)
        val downgraded = wrapped.copy(iterations = 1)
        assertTrue(CryptoEngine.unwrapDekWithSecret(downgraded, "password-123") is AppResult.Err)

        // Crafted backup file with absurd iterations is rejected pre-derive.
        val crafted = JSONObject()
            .put("magic", "LOCKET_ENCRYPTED_BACKUP")
            .put("version", 2)
            .put("salt", CryptoEngine.b64Encode(salt))
            .put("iterations", Int.MAX_VALUE)
            .put("iv", "aXY=")
            .put("ciphertext", "Y3Q=")
            .toString()
        assertTrue(
            EncryptedBackupManager.decryptAndPreview(crafted, "passphrase-1") is AppResult.Err
        )
        assertTrue(
            EncryptedBackupManager.exportEncrypted(
                JSONObject(), "passphrase-1", "تست", kdfIterations = 10
            ) is AppResult.Err
        )
    }

    // ---- clipboard ----

    @Test
    fun `clipboard clears only if it still holds the copied secret`() {
        assertTrue(VaultRepository.shouldClearClipboard("s3cret", "s3cret"))
        assertFalse(VaultRepository.shouldClearClipboard("user copied this later", "s3cret"))
        assertFalse(VaultRepository.shouldClearClipboard(null, "s3cret"))
        assertFalse(VaultRepository.shouldClearClipboard("", "s3cret"))
    }

    // ---- TOTP strictness + password classes ----

    @Test
    fun `totp rejects unknown algorithm and short secrets`() {
        assertEquals(TotpAlgorithm.SHA1, TotpAlgorithm.fromString(null))
        assertEquals(TotpAlgorithm.SHA1, TotpAlgorithm.fromString(""))
        assertEquals(TotpAlgorithm.SHA256, TotpAlgorithm.fromString("SHA-256"))
        assertNull(TotpAlgorithm.fromString("MD5"))
        assertNull(TotpAlgorithm.fromString("SHA384"))

        val goodSecret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
        assertFalse(
            TotpEngine.parseOtpAuthUri(
                "otpauth://totp/Example:user?secret=$goodSecret&algorithm=MD5"
            ).isOk
        )
        // 8-char Base32 = 5 decoded bytes: too short.
        assertFalse(
            TotpEngine.parseOtpAuthUri("otpauth://totp/Example:user?secret=GEZDGNBV").isOk
        )
        assertFalse(
            TotpEngine.generateCode(TotpConfig(secretBase32 = "GEZDGNBV")).isOk
        )
        // 16-char Base32 (80-bit) remains acceptable.
        assertTrue(TotpEngine.isSecretLongEnough("GEZDGNBVGY3TQOJQ"))
    }

    @Test
    fun `password generator guarantees every selected class`() {
        repeat(60) {
            val pwd = PasswordGenerator.generate(length = 12)
            assertEquals(12, pwd.length)
            assertTrue(pwd.any { it.isUpperCase() })
            assertTrue(pwd.any { it.isLowerCase() })
            assertTrue(pwd.any { it.isDigit() })
            assertTrue(pwd.any { !it.isLetterOrDigit() })
        }
        repeat(20) {
            val digitsOnly = PasswordGenerator.generate(
                length = 10, useUpper = false, useLower = false,
                useDigits = true, useSymbols = false
            )
            assertTrue(digitsOnly.all { it.isDigit() })
            val noClasses = PasswordGenerator.generate(
                length = 10, useUpper = false, useLower = false,
                useDigits = false, useSymbols = false
            )
            assertTrue(noClasses.any { it.isLowerCase() })
            assertTrue(noClasses.any { it.isDigit() })
        }
    }

    // ---- spool cap / TTL ----

    @Test
    fun `spool enforces entry cap ttl and body size`() {
        val dir = File(
            ApplicationProvider.getApplicationContext<Context>().cacheDir,
            "spool_stage2_${UUID.randomUUID()}"
        )
        try {
            var now = 1_750_000_000_000L
            val spool = LockedSmsSpool(
                dir, InMemoryKeystoreProvider(),
                maxEntries = 2, ttlMillis = 60_000L, nowMillis = { now }
            )
            assertNotNull(spool.enqueue(RawSmsInput("BANK1", "برداشت 100,000 ریال", now)))
            assertNotNull(spool.enqueue(RawSmsInput("BANK2", "واریز 200,000 ریال", now)))
            assertNull("third entry over cap must be rejected", spool.enqueue(
                RawSmsInput("BANK3", "واریز 300,000 ریال", now)
            ))
            assertEquals(2, spool.pendingCount())
            assertNull(spool.enqueue(
                RawSmsInput("BANK1", "x".repeat(LockedSmsSpool.MAX_BODY_CHARS + 1), now)
            ))
            // Past TTL everything expires instead of living forever.
            now += 61_000L
            assertEquals(0, spool.pendingCount())
            assertTrue(spool.peekAll().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---- backup DEK copy ----

    @Test
    fun `backup payload build does not zero or mutate caller dek`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = LocketDatabase.buildForTests(context, "stage2_backup_${UUID.randomUUID()}.db")
        try {
            val dek = CryptoEngine.generateDek()
            val snapshot = dek.copyOf()
            EncryptedBackupManager.buildFullDatabasePayload(db, uid, dek)
            assertArrayEquals(snapshot, dek)
            EncryptedBackupManager.restoreFullDatabasePayload(
                db, uid, dek, JSONObject()
            )
            assertArrayEquals(snapshot, dek)
        } finally {
            db.close()
        }
    }
}
