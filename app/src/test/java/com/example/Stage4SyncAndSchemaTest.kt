package com.example

import com.example.core.account.EncryptedEnvelope
import com.example.core.account.LocalMockBackend
import com.example.core.config.SupabaseConfig
import com.example.core.crypto.CryptoEngine
import com.example.core.sync.InMemorySyncOutboxStore
import com.example.core.sync.PlainSyncRecord
import com.example.core.sync.SyncEngine
import com.example.core.sync.SyncRecordApplier
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage4SyncAndSchemaTest {

    @Test
    fun `T14 deleteOutboxIfVersion preserves newer concurrent local edit`() = runTest {
        val store = InMemorySyncOutboxStore()
        val envV1 = EncryptedEnvelope("acc1", "note", "n1", "ct1", "iv1", version = 1L, updatedAt = 100L, deleted = false, originDeviceId = "devA")
        val envV2 = envV1.copy(ciphertextBase64 = "ct2", version = 2L, updatedAt = 200L)

        store.upsertOutbox(envV1, 100L)
        // Concurrent local edit bumps record to version 2 while version 1 is in flight
        store.upsertOutbox(envV2, 200L)

        val deleted = store.deleteOutboxIfVersion("acc1", "note", "n1", version = 1L)
        assertEquals(0, deleted)
        assertEquals(1, store.countOutbox("acc1"))
        assertEquals(2L, store.getOutboxBatch("acc1", 10).first().version)

        // Matching version deletes cleanly
        assertEquals(1, store.deleteOutboxIfVersion("acc1", "note", "n1", version = 2L))
        assertEquals(0, store.countOutbox("acc1"))
    }

    @Test
    fun `T14 pullSinceSeq paginates same-millisecond writes without skipping or duplicating`() = runTest {
        val dir = Files.createTempDirectory("locket_t14_seq").toFile()
        try {
            val backend = LocalMockBackend(dir, kdfIterations = 1_000)
            val reg = backend.register("seq@example.test", "StrongPass!9", "تست", null, "Dev1").getOrNull()!!
            val accId = reg.first.profile.id
            val devId = reg.first.deviceId
            val dek = reg.first.dek

            val outbox = InMemorySyncOutboxStore()
            val engine = SyncEngine(backend, isCloudConfigured = false, outboxStore = outbox, batchSize = 2)

            // Enqueue 5 distinct records sharing the exact SAME updatedAt millisecond
            val sameTs = 1_750_000_000_000L
            for (i in 1..5) {
                engine.enqueueEncrypted(
                    PlainSyncRecord(accId, "note", "n$i", """{"idx":$i}""", version = 1L, updatedAt = sameTs),
                    dek,
                    devId
                )
            }

            val cycle1 = engine.syncOnce(accId, devId, dek, isOnWifi = true, wifiOnly = true, force = true)
            assertEquals(5, cycle1.pushedCount)
            assertEquals(5, cycle1.pulledRecords.size)
            assertEquals(setOf("n1", "n2", "n3", "n4", "n5"), cycle1.pulledRecords.map { it.recordId }.toSet())
            assertTrue(engine.lastPulledSeq(accId) >= 5L)

            // Second sync returns 0 records (cursor strictly advances past last seq)
            val cycle2 = engine.syncOnce(accId, devId, dek, isOnWifi = true, wifiOnly = true, force = true)
            assertEquals(0, cycle2.pulledRecords.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `T14 SyncRecordApplier breaks identical version and timestamp ties via originDeviceId`() {
        val incomingHigher = PlainSyncRecord("a", "note", "n1", "{}", version = 2L, updatedAt = 500L, deleted = false, originDeviceId = "devZ")
        val incomingLower = incomingHigher.copy(originDeviceId = "devA")
        assertTrue(SyncRecordApplier.shouldAccept(2L, false, 500L, incomingHigher, existingOriginDeviceId = "devB"))
        assertFalse(SyncRecordApplier.shouldAccept(2L, false, 500L, incomingLower, existingOriginDeviceId = "devB"))
    }

    @Test
    fun `I04 LocalMockBackend quarantines corrupt JSON loudly instead of swallowing silently`() {
        val dir = Files.createTempDirectory("locket_i04_corrupt").toFile()
        try {
            val storeFile = File(dir, "locket_mock_remote_v1.json")
            storeFile.writeText("{not-valid-json")

            val backend = LocalMockBackend(dir, kdfIterations = 1_000)
            assertNotNull("Expected loud error message when mock store is corrupt", backend.lastLoadErrorFa)
            assertFalse("Corrupt file should be moved aside", storeFile.exists())
            val quarantined = dir.listFiles()?.filter { it.name.contains(".corrupt-") }.orEmpty()
            assertEquals(1, quarantined.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `Supabase backend is enabled with the dedicated Locket Kotlin project`() {
        org.junit.Assert.assertTrue(SupabaseConfig.ENABLE_SUPABASE_BACKEND)
        org.junit.Assert.assertTrue(SupabaseConfig.isConfigured)
        org.junit.Assert.assertEquals(
            "https://mthlcoisnwacsefgemwv.supabase.co",
            SupabaseConfig.PROJECT_URL
        )
        // Email flows stay honestly off until custom SMTP exists.
        assertFalse(SupabaseConfig.EMAIL_VERIFICATION_ENABLED)
        assertFalse(SupabaseConfig.PASSWORD_RESET_EMAIL_ENABLED)
    }
}
