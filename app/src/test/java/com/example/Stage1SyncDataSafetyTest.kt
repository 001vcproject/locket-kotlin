package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.account.EncryptedEnvelope
import com.example.core.account.LocalMockBackend
import com.example.core.account.PushRowResult
import com.example.core.account.SupabaseBackend
import com.example.core.account.SupabaseSessionStore
import com.example.core.account.SupabaseTransport
import com.example.core.crypto.CryptoEngine
import com.example.core.data.LocketDatabase
import com.example.core.data.NoteEntity
import com.example.core.data.OtherAssetEntity
import com.example.core.sync.InMemorySyncOutboxStore
import com.example.core.sync.PlainSyncRecord
import com.example.core.sync.RoomSyncOutboxStore
import com.example.core.sync.SyncEngine
import com.example.core.sync.SyncPageApplier
import com.example.core.sync.SyncRecordApplier
import com.example.core.sync.SyncRecordSerializer
import com.example.core.util.AppResult
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage1SyncDataSafetyTest {

    private class MemorySessionStore : SupabaseSessionStore {
        var json: String? = null
        override fun load(): String? = json
        override fun save(json: String?) { this.json = json }
    }

    @Test
    fun `C-01 every SyncRecordSerializer record type is allowed by latest Supabase SQL migration`() {
        val projectRoot = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "supabase/migrations").isDirectory }
            ?: error("Could not locate supabase/migrations directory from user.dir")
        val migrationsDir = File(projectRoot, "supabase/migrations")
        val migrationFiles = migrationsDir.listFiles { f -> f.extension == "sql" }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue("Expected at least one migration file", migrationFiles.isNotEmpty())

        // Extract the LAST record_type CHECK (record_type in (...)) allow-list across migrations
        val regex = Regex("""record_type\s+in\s*\(([^)]+)\)""", RegexOption.IGNORE_CASE)
        var allowed: Set<String> = emptySet()
        for (file in migrationFiles) {
            val sql = file.readText(Charsets.UTF_8)
            regex.findAll(sql).forEach { m ->
                allowed = Regex("""'([^']+)'""").findAll(m.groupValues[1])
                    .map { it.groupValues[1] }
                    .toSet()
            }
        }
        assertTrue("Expected non-empty record_type allow-list in migrations", allowed.isNotEmpty())

        // Verify ALL_RECORD_TYPES AND every TYPE_* constant via reflection
        val reflectedTypes = SyncRecordSerializer::class.java.declaredFields
            .filter { it.name.startsWith("TYPE_") && it.type == String::class.java }
            .map { it.get(null) as String }
            .toSet()
        assertEquals(reflectedTypes, SyncRecordSerializer.ALL_RECORD_TYPES.toSet())

        val missing = reflectedTypes - allowed
        assertTrue(
            "Client record types missing from Supabase SQL allow-list: $missing (allowed=$allowed)",
            missing.isEmpty()
        )
        assertTrue(allowed.contains("other_asset"))
    }

    @Test
    fun `C-02 SupabaseBackend never treats Unauthorized, quota, schema mismatch, or clock skew as accepted`() = runTest {
        val uid = "11111111-1111-1111-1111-111111111111"
        val deviceId = "dddddddd-dddd-dddd-dddd-dddddddddddd"
        val dek = ByteArray(32) { 7 }
        val w = CryptoEngine.wrapDekWithSecret(dek, "password-123", 10_000)

        val responses = mutableMapOf<String, SupabaseTransport.Response>()
        val transport = object : SupabaseTransport {
            override fun request(
                method: String,
                url: String,
                headers: Map<String, String>,
                body: String?
            ): SupabaseTransport.Response = when {
                url.contains("grant_type=password") -> SupabaseTransport.Response(
                    200, JSONObject()
                        .put("access_token", "tok").put("refresh_token", "ref").put("expires_in", 3600)
                        .put("user", JSONObject().put("id", uid).put("email", "o@example.test")).toString()
                )
                url.contains("/rpc/register_device") -> SupabaseTransport.Response(
                    200, JSONObject().put("id", deviceId).put("account_id", uid).toString()
                )
                url.contains("/rest/v1/profiles") -> SupabaseTransport.Response(
                    200, JSONArray().put(
                        JSONObject().put("id", uid).put("email", "o@example.test")
                            .put("display_name", "تست").put("avatar_initial", "ت")
                            .put("role", "main_admin").put("created_at", 1L).put("updated_at", 1L)
                    ).toString()
                )
                url.contains("/rest/v1/key_wraps") -> SupabaseTransport.Response(
                    200, JSONArray().put(
                        JSONObject()
                            .put("password_wrapped_dek", w.wrappedBase64).put("password_kdf_salt", w.saltBase64)
                            .put("password_kdf_iterations", w.iterations).put("password_wrap_iv", w.ivBase64)
                            .put("recovery_wrapped_dek", w.wrappedBase64).put("recovery_kdf_salt", w.saltBase64)
                            .put("recovery_kdf_iterations", w.iterations).put("recovery_wrap_iv", w.ivBase64)
                            .put("key_version", 1)
                    ).toString()
                )
                url.contains("/rest/v1/sync_records") -> {
                    val arr = JSONArray(body ?: "[]")
                    if (arr.length() > 1) {
                        SupabaseTransport.Response(400, """{"message":"batch error"}""")
                    } else {
                        val id = arr.getJSONObject(0).getString("record_id")
                        responses[id] ?: SupabaseTransport.Response(400, """{"message":"unknown"}""")
                    }
                }
                else -> SupabaseTransport.Response(404, "{}")
            }
        }

        responses["stale"] = SupabaseTransport.Response(403, """{"message":"STALE_VERSION"}""")
        responses["quota"] = SupabaseTransport.Response(400, """{"message":"sync_quota_exceeded"}""")
        responses["schema"] = SupabaseTransport.Response(400, """{"code":"23514","message":"violates check constraint sync_records_record_type_check"}""")
        responses["clock"] = SupabaseTransport.Response(400, """{"message":"sync_record_stamp"}""")
        responses["auth"] = SupabaseTransport.Response(401, """{"message":"JWT expired"}""")

        val backend = SupabaseBackend(
            projectUrl = "https://example.supabase.co",
            anonKey = "anon",
            transport = transport,
            sessionStore = MemorySessionStore(),
            kdfIterations = 10_000
        )
        assertTrue(backend.signIn("o@example.test", "password-123", "Phone") is AppResult.Ok)

        val envs = listOf("stale", "quota", "schema", "clock", "auth").map { id ->
            EncryptedEnvelope(uid, "other_asset", id, "Y3Q=", "aXY=", 1L, 1_750_000_000_000L, false, deviceId)
        }
        val outbox = InMemorySyncOutboxStore()
        val engine = SyncEngine(backend, isCloudConfigured = true, outboxStore = outbox, batchSize = 10)
        envs.forEach { outbox.upsertOutbox(it, 1L) }

        val res = engine.syncOnce(uid, deviceId, dek, isOnWifi = true, wifiOnly = true, force = true)
        assertEquals("Zero rows may be falsely marked accepted/pushed", 0, res.pushedCount)
        assertEquals("Every rejected row must stay in outbox (never silently dropped)", 5, outbox.countOutbox(uid))
        assertEquals(3, res.permanentFailures.size) // quota, schema, clock
        assertEquals(1, res.supersededEnvelopes.size) // stale
        assertTrue("Expected auth error surfaced", res.error != null)
        assertTrue(outbox.getQuarantined(uid).map { it.recordId }.containsAll(listOf("quota", "schema", "clock")))
    }

    @Test
    fun `C-02 two phones editing the same record converge after superseded pull merge and version bump`() = runTest {
        val dir = Files.createTempDirectory("locket_c02_converge").toFile()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbA = LocketDatabase.buildForTests(context, "c02_phone_a.db")
        val dbB = LocketDatabase.buildForTests(context, "c02_phone_b.db")
        try {
            val backend = LocalMockBackend(dir, kdfIterations = 1_000)
            val reg = backend.register("pair@example.test", "StrongPass!9", "مالک", null, "PhoneA").getOrNull()!!
            val accId = reg.first.profile.id
            val devA = reg.first.deviceId
            val dek = reg.first.dek
            val devB = backend.signIn("pair@example.test", "StrongPass!9", "PhoneB").getOrNull()!!.deviceId

            val engineA = SyncEngine(backend, isCloudConfigured = true, outboxStore = RoomSyncOutboxStore { dbA.syncDao() })
            val engineB = SyncEngine(backend, isCloudConfigured = true, outboxStore = RoomSyncOutboxStore { dbB.syncDao() })
            val applierA = SyncRecordApplier(dbA)
            val applierB = SyncRecordApplier(dbB)

            // Both start from shared note v1
            val v1 = NoteEntity(
                id = "note-shared", accountId = accId, title = "اولیه", noteType = "NOTE",
                bodyEncrypted = "ct1", bodyIv = "iv1", createdAt = 1000L, updatedAt = 1000L, version = 1L
            )
            dbA.notebookDao().upsertNote(v1)
            dbB.notebookDao().upsertNote(v1)
            engineA.enqueueEncrypted(SyncRecordSerializer.fromNote(v1), dek, devA)
            engineA.syncOnce(accId, devA, dek, true, true, true)
            engineB.syncOnce(
                accId, devB, dek, true, true, true,
                pageApplier = SyncPageApplier { a, i, s, w, sn, mf, n ->
                    applierB.applyPageAndCommitCursor(a, i, s, w, sn, mf, n)
                }
            )

            // Phone A edits to v2 and pushes first
            val aV2 = v1.copy(title = "ویرایش گوشی الف", updatedAt = 1_750_000_002_000L, version = 2L)
            dbA.notebookDao().upsertNote(aV2)
            engineA.enqueueEncrypted(SyncRecordSerializer.fromNote(aV2), dek, devA)
            engineA.syncOnce(accId, devA, dek, true, true, true)

            // Phone B concurrently edits locally to v2 (will hit Superseded on push!)
            val bV2 = v1.copy(title = "ویرایش گوشی ب", updatedAt = 1_750_000_003_000L, version = 2L)
            dbB.notebookDao().upsertNote(bV2)
            engineB.enqueueEncrypted(SyncRecordSerializer.fromNote(bV2), dek, devB)

            val cycleB = engineB.syncOnce(
                accId, devB, dek, true, true, true,
                pageApplier = SyncPageApplier { a, i, s, w, sn, mf, n ->
                    applierB.applyPageAndCommitCursor(a, i, s, w, sn, mf, n)
                },
                onResolveSuperseded = { a, sup, rem ->
                    applierB.buildSupersededRequeueRecords(a, sup, rem, nowMillis = 1_750_000_004_000L)
                }
            )
            assertTrue("Expected conflict resolved and pushed cleanly", cycleB.supersededEnvelopes.isEmpty())
            assertEquals("Outbox should be drained only after v3 accepted", 0, engineB.pendingCount(accId))

            // Remote now holds v3; Phone A pulls and converges on the exact same v3
            engineA.syncOnce(
                accId, devA, dek, true, true, true,
                pageApplier = SyncPageApplier { a, i, s, w, sn, mf, n ->
                    applierA.applyPageAndCommitCursor(a, i, s, w, sn, mf, n)
                }
            )
            val remoteNote = backend.inspectRawStoredEnvelopes(accId).first { it.recordId == "note-shared" }
            assertEquals(3L, remoteNote.version)
            val noteA = dbA.notebookDao().findNoteById("note-shared")!!
            val noteB = dbB.notebookDao().findNoteById("note-shared")!!
            assertEquals(noteA.version, noteB.version)
            assertEquals(noteA.title, noteB.title)
        } finally {
            dbA.close(); dbB.close()
            context.deleteDatabase("c02_phone_a.db")
            context.deleteDatabase("c02_phone_b.db")
            dir.deleteRecursively()
        }
    }

    @Test
    fun `C-03 undecryptable envelope is never marked seen and does not advance committed cursor`() = runTest {
        val dir = Files.createTempDirectory("locket_c03_cursor").toFile()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = LocketDatabase.buildForTests(context, "c03_cursor.db")
        try {
            val backend = LocalMockBackend(dir, kdfIterations = 1_000)
            val reg = backend.register("c03@example.test", "StrongPass!9", "تست", null, "Dev1").getOrNull()!!
            val accId = reg.first.profile.id
            val devId = reg.first.deviceId
            val dek = reg.first.dek
            val wrongDek = CryptoEngine.generateDek()

            val asset = OtherAssetEntity(
                id = "asset-1", accountId = accId, assetKey = "geram18", customName = "",
                unitFa = "گرم", quantity = 5.0, createdAt = 1000L, updatedAt = 1_750_000_001_000L, version = 1L
            )
            val goodEnv = CryptoEngine.encryptString(SyncRecordSerializer.fromOtherAsset(asset).jsonPayload, dek)
            val badEnv = CryptoEngine.encryptString("""{"id":"bad"}""", wrongDek)

            backend.pushBatch(
                accId, devId,
                listOf(
                    EncryptedEnvelope(accId, "other_asset", "bad-1", badEnv.ciphertextBase64, badEnv.ivBase64, 1L, 1_750_000_001_000L, false, devId),
                    EncryptedEnvelope(accId, "other_asset", "asset-1", goodEnv.ciphertextBase64, goodEnv.ivBase64, 1L, 1_750_000_002_000L, false, devId)
                )
            )

            val outbox = RoomSyncOutboxStore { db.syncDao() }
            val engine = SyncEngine(backend, isCloudConfigured = true, outboxStore = outbox)
            val applier = SyncRecordApplier(db)

            val cycle = engine.syncOnce(
                accId, devId, dek, true, true, true,
                pageApplier = SyncPageApplier { a, i, s, w, sn, mf, n ->
                    applier.applyPageAndCommitCursor(a, i, s, w, sn, mf, n)
                }
            )
            // Bad record at seq 1 is quarantined, NEVER marked seen, and cursor stays BEFORE seq 1!
            assertEquals(1, cycle.quarantined.size)
            assertEquals("bad-1", cycle.quarantined.first().recordId)
            assertEquals("Cursor must not advance past undecryptable seq 1", 0L, outbox.getLastPulledSeq(accId))
            assertFalse("Undecryptable seq must never be marked seen", 1L in outbox.getRecentPulledSeqs(accId))
            // Valid record at seq 2 IS applied atomically
            assertNotNull(db.assetsDao().findOtherAssetById("asset-1"))
            assertTrue(2L in outbox.getRecentPulledSeqs(accId))
        } finally {
            db.close()
            context.deleteDatabase("c03_cursor.db")
            dir.deleteRecursively()
        }
    }

    @Test
    fun `C-03 fatal error inside pageApplier rolls back records and leaves cursor unchanged`() = runTest {
        val dir = Files.createTempDirectory("locket_c03_rollback").toFile()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = LocketDatabase.buildForTests(context, "c03_rollback.db")
        try {
            val backend = LocalMockBackend(dir, kdfIterations = 1_000)
            val reg = backend.register("c03r@example.test", "StrongPass!9", "تست", null, "Dev1").getOrNull()!!
            val accId = reg.first.profile.id
            val devId = reg.first.deviceId
            val dek = reg.first.dek

            val note = NoteEntity(
                id = "n-roll", accountId = accId, title = "تست", noteType = "NOTE",
                bodyEncrypted = "ct", bodyIv = "iv", createdAt = 1000L, updatedAt = 1_750_000_001_000L, version = 1L
            )
            val enc = CryptoEngine.encryptString(SyncRecordSerializer.fromNote(note).jsonPayload, dek)
            backend.pushBatch(
                accId, devId,
                listOf(EncryptedEnvelope(accId, "note", "n-roll", enc.ciphertextBase64, enc.ivBase64, 1L, 1_750_000_001_000L, false, devId))
            )

            val outbox = RoomSyncOutboxStore { db.syncDao() }
            val engine = SyncEngine(backend, isCloudConfigured = true, outboxStore = outbox)

            val cycle = engine.syncOnce(
                accId, devId, dek, true, true, true,
                pageApplier = SyncPageApplier { _, _, _, _, _, _, _ ->
                    SyncRecordApplier.PageApplyResult(0, emptySet(), emptyList(), fatalError = IllegalStateException("process killed"))
                }
            )
            assertNotNull("Expected failure surfaced", cycle.error)
            assertEquals("Cursor must stay 0 when page commit fails", 0L, outbox.getLastPulledSeq(accId))
            assertTrue("Seen seqs must stay empty", outbox.getRecentPulledSeqs(accId).isEmpty())
            assertNull(db.notebookDao().findNoteById("n-roll"))
        } finally {
            db.close()
            context.deleteDatabase("c03_rollback.db")
            dir.deleteRecursively()
        }
    }
}
