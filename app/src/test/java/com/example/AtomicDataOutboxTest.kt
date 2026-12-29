package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.account.EncryptedEnvelope
import com.example.core.account.LocalMockBackend
import com.example.core.backup.EncryptedBackupManager
import com.example.core.data.LocketDatabase
import com.example.core.data.ReminderEntity
import com.example.core.di.AppContainer
import com.example.core.notifications.LocketNotifications
import com.example.core.sync.InMemorySyncOutboxStore
import com.example.core.sync.PlainSyncRecord
import com.example.core.sync.QuarantinedRecord
import com.example.core.sync.RoomSyncOutboxStore
import com.example.core.sync.SyncEngine
import com.example.core.sync.SyncOutboxUnavailableException
import com.example.core.sync.SyncRecordSerializer
import com.example.core.util.AppResult
import com.example.core.util.JalaliDate
import com.example.modules.accounting.AccountingRepository
import com.example.modules.accounting.RawSmsInput
import com.example.modules.assets.OtherAssetsRepository
import com.example.modules.notebook.NotebookRepository
import com.example.modules.notebook.ReminderKind
import com.example.modules.notebook.ReminderScheduler
import com.example.modules.vault.VaultRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files

/**
 * Task B (atomic data+outbox): every repository mutation writes its data
 * row and enqueues the encrypted sync record in ONE Room transaction.
 * If the enqueue fails (missing DEK / closed DB), the data write must
 * roll back with it; reminder alarms fire only after commit; import and
 * backup-restore flush their sync records inside their transactions.
 */
@RunWith(RobolectricTestRunner::class)
class AtomicDataOutboxTest {

    private val dek = ByteArray(32) { it.toByte() }

    private fun newDb(): LocketDatabase {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        return Room.inMemoryDatabaseBuilder(ctx, LocketDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    /** Sync hook that can be switched to failing (simulates missing DEK). */
    private class SwitchableHook {
        var fail = false
        val records = mutableListOf<PlainSyncRecord>()
        val hook: suspend (PlainSyncRecord) -> Unit = { record ->
            if (fail) throw SyncOutboxUnavailableException("simulated missing DEK")
            records.add(record)
        }
    }

    private class RecordingScheduler : ReminderScheduler {
        val events = mutableListOf<String>()
        override fun schedule(reminder: ReminderEntity) {
            events.add("schedule:${reminder.id}")
        }
        override fun cancel(reminderId: String) {
            events.add("cancel:$reminderId")
        }
    }

    private suspend fun assertThrows(block: suspend () -> Unit) {
        try {
            block()
            fail("expected the enqueue failure to propagate")
        } catch (expected: SyncOutboxUnavailableException) {
            // expected: the whole mutation must roll back
        }
    }

    @Test
    fun `note write rolls back when the sync enqueue fails`() = runBlocking {
        val db = newDb()
        try {
            val hook = SwitchableHook().apply { fail = true }
            val repo = NotebookRepository(
                db.notebookDao(), db.accountingDao(), db.alertsDao(),
                onRecordChanged = hook.hook, database = db
            )
            assertThrows {
                repo.saveNote("acc", dek, null, "یادداشت", "NOTE", "متن")
            }
            assertTrue(
                "rolled-back note must not exist locally",
                db.notebookDao().getNotesOnce("acc").isEmpty()
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun `reminder alarm fires only after commit and never on rollback`() = runBlocking {
        val db = newDb()
        try {
            val order = mutableListOf<String>()
            val scheduler = RecordingScheduler()
            var failHook = false
            val repo = NotebookRepository(
                db.notebookDao(), db.accountingDao(), db.alertsDao(),
                onRecordChanged = {
                    order.add("enqueue-in-txn:${db.inTransaction()}")
                    if (failHook) throw SyncOutboxUnavailableException("missing DEK")
                },
                reminderScheduler = object : ReminderScheduler {
                    override fun schedule(reminder: ReminderEntity) {
                        order.add("schedule-after-commit:${db.inTransaction()}")
                        scheduler.schedule(reminder)
                    }
                    override fun cancel(reminderId: String) = scheduler.cancel(reminderId)
                },
                database = db
            )
            val saved = repo.saveReminder(
                accountId = "acc", title = "دارو", kind = ReminderKind.MEDICATION,
                date = JalaliDate(1405, 1, 10), hour = 9, minute = 0,
                recurrence = "ONCE"
            )
            assertTrue(saved is AppResult.Ok)
            assertEquals(
                listOf("enqueue-in-txn:true", "schedule-after-commit:false"),
                order
            )

            failHook = true
            assertThrows {
                repo.saveReminder(
                    accountId = "acc", title = "دوم", kind = ReminderKind.CUSTOM,
                    date = JalaliDate(1405, 1, 11), hour = 9, minute = 0,
                    recurrence = "ONCE"
                )
            }
            assertEquals(
                "only the committed reminder may exist",
                1, db.notebookDao().getRemindersOnce("acc").size
            )
            assertEquals(
                "no alarm may be armed for the rolled-back reminder",
                1, scheduler.events.size
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun `deleteReminder rollback keeps the reminder and its alarm`() = runBlocking {
        val db = newDb()
        try {
            val hook = SwitchableHook()
            val scheduler = RecordingScheduler()
            val repo = NotebookRepository(
                db.notebookDao(), db.accountingDao(), db.alertsDao(),
                onRecordChanged = hook.hook,
                reminderScheduler = scheduler,
                database = db
            )
            val saved = (repo.saveReminder(
                accountId = "acc", title = "قرار", kind = ReminderKind.APPOINTMENT,
                date = JalaliDate(1405, 2, 1), hour = 10, minute = 0,
                recurrence = "ONCE"
            ) as AppResult.Ok).value
            scheduler.events.clear()

            hook.fail = true
            assertThrows { repo.deleteReminder(saved.id) }
            val stored = db.notebookDao().findReminderById(saved.id)
            assertFalse("tombstone must roll back", stored!!.deleted)
            assertTrue(
                "alarm must not be cancelled for a rolled-back delete",
                scheduler.events.isEmpty()
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun `vault and other-asset writes roll back when enqueue fails`() = runBlocking {
        val db = newDb()
        try {
            val hook = SwitchableHook().apply { fail = true }
            val vault = VaultRepository(
                db.vaultDao(),
                CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                onRecordChanged = hook.hook, database = db
            )
            assertThrows {
                vault.saveItem(
                    accountId = "acc", dek = dek, itemKind = "LOGIN",
                    title = "ایمیل", usernameOrLabel = "user",
                    websiteOrApp = "example.com", secret = "s3cret", notes = ""
                )
            }
            assertTrue(db.vaultDao().getVaultItemsOnce("acc").isEmpty())

            val assets = OtherAssetsRepository(
                db.assetsDao(), onRecordChanged = hook.hook, database = db
            )
            assertThrows {
                assets.saveAsset(
                    accountId = "acc", assetKey = "custom", customName = "طلا",
                    unitFa = "گرم", quantity = 2.0, manualUnitPriceRial = 1_000_000L
                )
            }
            assertTrue(db.assetsDao().getOtherAssetsOnce("acc").isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun `category write rolls back when enqueue fails`() = runBlocking {
        val db = newDb()
        try {
            val hook = SwitchableHook().apply { fail = true }
            val repo = AccountingRepository(
                db.accountingDao(), db.alertsDao(),
                onRecordChanged = hook.hook, database = db
            )
            assertThrows { repo.addCategory("acc", "سفر", "EXPENSE") }
            assertTrue(db.accountingDao().getCategoriesOnce("acc").isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun `payment rolls back debt and payment together when enqueue fails`() = runBlocking {
        val db = newDb()
        try {
            val hook = SwitchableHook()
            val scheduler = RecordingScheduler()
            val repo = NotebookRepository(
                db.notebookDao(), db.accountingDao(), db.alertsDao(),
                onRecordChanged = hook.hook,
                reminderScheduler = scheduler,
                database = db
            )
            val debt = (repo.saveDebtOrCheck(
                accountId = "acc", itemKind = "DEBT", direction = "I_OWE",
                personName = "علی", title = "قرض", totalAmountRial = 5_000_000L,
                dueDate = JalaliDate(1405, 3, 1)
            ) as AppResult.Ok).value
            val schedulerEventsAfterCreate = scheduler.events.size

            hook.fail = true
            assertThrows {
                repo.recordPayment("acc", debt.id, 2_000_000L, "CASH")
            }
            assertTrue(
                "payment row must roll back",
                db.notebookDao().getPaymentsOnce("acc").isEmpty()
            )
            assertEquals(
                "debt paid amount must roll back",
                0L, db.notebookDao().findDebtById(debt.id)!!.paidAmountRial
            )
            assertEquals(
                "no alarm change for a rolled-back payment",
                schedulerEventsAfterCreate, scheduler.events.size
            )
        } finally {
            db.close()
        }
    }

    @Test
    fun `sms import flushes sync records inside the transaction and rolls back whole batch`() =
        runBlocking {
            val db = newDb()
            try {
                val hook = SwitchableHook()
                val inTransactionFlags = mutableListOf<Boolean>()
                val repo = AccountingRepository(
                    db.accountingDao(), db.alertsDao(),
                    onRecordChanged = { record ->
                        inTransactionFlags.add(db.inTransaction())
                        hook.hook(record)
                    },
                    database = db
                )
                val sms = RawSmsInput(
                    sender = "982000333",
                    body = "بانک ملت\nواریز 100,000 ریال\nحساب 1234\nمانده 500,000 ریال\n1404/05/10 12:30",
                    receivedAtMillis = 1_750_000_000_000L
                )
                repo.importMessages(
                    "acc", listOf(sms), 0L,
                    detectInternalTransfers = false, autoSuggest = false
                )
                assertTrue("import must enqueue sync records", hook.records.isNotEmpty())
                assertTrue(
                    "every import enqueue must run inside the import transaction",
                    inTransactionFlags.all { it }
                )
                assertEquals(1, db.accountingDao().getSendersOnce("acc").size)

                // A failing enqueue must roll back the ENTIRE batch,
                // including default categories created by the import.
                val db2 = newDb()
                try {
                    val failing = SwitchableHook().apply { fail = true }
                    val repo2 = AccountingRepository(
                        db2.accountingDao(), db2.alertsDao(),
                        onRecordChanged = failing.hook, database = db2
                    )
                    assertThrows {
                        repo2.importMessages(
                            "acc", listOf(sms), 0L,
                            detectInternalTransfers = false, autoSuggest = false
                        )
                    }
                    assertTrue(db2.accountingDao().getSendersOnce("acc").isEmpty())
                    assertTrue(db2.accountingDao().getTransactionsOnce("acc").isEmpty())
                    assertTrue(db2.accountingDao().getCategoriesOnce("acc").isEmpty())
                } finally {
                    db2.close()
                }
            } finally {
                db.close()
            }
        }

    @Test
    fun `backup restore flushes inside its transaction and rolls back on enqueue failure`() =
        runBlocking {
            val db1 = newDb()
            val db2 = newDb()
            try {
                val repo1 = NotebookRepository(
                    db1.notebookDao(), db1.accountingDao(), db1.alertsDao(),
                    database = db1
                )
                repo1.saveNote("acc", dek, null, "یادداشت", "NOTE", "متن پشتیبان")
                val payload = EncryptedBackupManager.buildFullDatabasePayload(db1, "acc", dek)

                var afterRestoreRan = false
                val inTransactionFlags = mutableListOf<Boolean>()
                assertThrows {
                    EncryptedBackupManager.restoreFullDatabasePayload(
                        db2, "acc", dek, payload,
                        onRecordChanged = {
                            inTransactionFlags.add(db2.inTransaction())
                            throw SyncOutboxUnavailableException("missing DEK")
                        },
                        afterRestore = { afterRestoreRan = true }
                    )
                }
                assertTrue(inTransactionFlags.isNotEmpty())
                assertTrue(
                    "restore enqueue must run inside the restore transaction",
                    inTransactionFlags.all { it }
                )
                assertTrue(
                    "restored rows must roll back with the failed enqueue",
                    db2.notebookDao().getNotesOnce("acc").isEmpty()
                )
                assertFalse("afterRestore must not run on rollback", afterRestoreRan)

                val summary = EncryptedBackupManager.restoreFullDatabasePayload(
                    db2, "acc", dek, payload,
                    onRecordChanged = { },
                    afterRestore = { afterRestoreRan = true }
                )
                assertEquals(1, summary.restoredNotes)
                assertEquals(1, db2.notebookDao().getNotesOnce("acc").size)
                assertTrue(afterRestoreRan)
            } finally {
                db1.close()
                db2.close()
            }
        }

    @Test
    fun `persistReminder is atomic and reports persisted only after commit`() = runBlocking {
        val db = newDb()
        try {
            val order = mutableListOf<String>()
            var failHook = true
            LocketNotifications.onReminderChanged = {
                order.add("enqueue-in-txn:${db.inTransaction()}")
                if (failHook) throw SyncOutboxUnavailableException("missing DEK")
            }
            LocketNotifications.onReminderPersisted = {
                order.add("persisted-after-commit:${db.inTransaction()}")
            }
            val reminder = ReminderEntity(
                id = "rem-1", accountId = "acc", title = "دارو",
                reminderType = "MEDICATION",
                targetJalaliYear = 1405, targetJalaliMonth = 1, targetJalaliDay = 10,
                nextTriggerAt = 1_800_000_000_000L,
                createdAt = 1_700_000_000_000L, updatedAt = 1_700_000_000_000L
            )
            assertThrows { LocketNotifications.persistReminder(db, reminder) }
            assertTrue(
                "reminder write must roll back with the failed enqueue",
                db.notebookDao().findReminderById("rem-1") == null
            )
            assertEquals(listOf("enqueue-in-txn:true"), order)

            failHook = false
            LocketNotifications.persistReminder(db, reminder)
            assertTrue(db.notebookDao().findReminderById("rem-1") != null)
            assertEquals(
                listOf(
                    "enqueue-in-txn:true",
                    "enqueue-in-txn:true",
                    "persisted-after-commit:false"
                ),
                order
            )
        } finally {
            LocketNotifications.onReminderChanged = null
            LocketNotifications.onReminderPersisted = null
            db.close()
        }
    }

    @Test
    fun `room outbox store throws on missing dao for writes but reads stay fail-safe`() =
        runBlocking {
            val store = RoomSyncOutboxStore { null }
            val envelope = EncryptedEnvelope(
                accountId = "acc", recordType = SyncRecordSerializer.TYPE_NOTE,
                recordId = "n1", ciphertextBase64 = "Y3Q=", ivBase64 = "aXY=",
                version = 1L, updatedAt = 1L, deleted = false, originDeviceId = "dev"
            )
            assertThrows { store.upsertOutbox(envelope, 1L) }
            assertThrows {
                store.upsertQuarantine(
                    "acc",
                    QuarantinedRecord(SyncRecordSerializer.TYPE_NOTE, "n1", "دلیل", 1L)
                )
            }
            // Reads/deletes/cursor while locked must not crash status or sync.
            assertEquals(0, store.countOutbox("acc"))
            assertEquals(0, store.countQuarantined("acc"))
            assertTrue(store.getOutboxBatch("acc", 10).isEmpty())
            assertEquals(0L, store.getLastPulledSeq("acc"))
        }

    @Test
    fun `enqueue with refreshStatus false does not publish status before commit`() = runBlocking {
        val dir = Files.createTempDirectory("locket_atomic_status").toFile()
        val backend = LocalMockBackend(dir, kdfIterations = 1_000)
        val outbox = InMemorySyncOutboxStore()
        val engine = SyncEngine(backend, isCloudConfigured = true, outboxStore = outbox)
        val record = PlainSyncRecord(
            accountId = "acc", recordType = SyncRecordSerializer.TYPE_NOTE,
            recordId = "n1", jsonPayload = "{}", version = 1L, updatedAt = 1L
        )
        engine.enqueueEncrypted(record, dek, "dev", refreshStatus = false)
        assertEquals(1, outbox.countOutbox("acc"))
        assertEquals(
            "status must not claim a queued record before the caller commits",
            0, engine.status.value.pendingOutboxCount
        )
        engine.refreshStatus("acc")
        assertEquals(1, engine.status.value.pendingOutboxCount)

        engine.enqueueEncrypted(
            record.copy(recordId = "n2"), dek, "dev", refreshStatus = true
        )
        assertEquals(2, engine.status.value.pendingOutboxCount)
    }

    @Test
    fun `container enqueue throws instead of silently dropping when locked`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(ctx, forceLocalBackend = true)
        // No DEK bound and no database open: the old code returned
        // silently and the change would never sync.
        assertThrows {
            container.enqueueSyncRecord(
                PlainSyncRecord(
                    accountId = "acc", recordType = SyncRecordSerializer.TYPE_NOTE,
                    recordId = "n1", jsonPayload = "{}", version = 1L, updatedAt = 1L
                )
            )
        }
    }

    @Test
    fun `data row and room outbox entry commit and roll back together`() = runBlocking {
        val db = newDb()
        try {
            val dir = Files.createTempDirectory("locket_atomic_e2e").toFile()
            val backend = LocalMockBackend(dir, kdfIterations = 1_000)
            var daoAvailable = true
            val engine = SyncEngine(
                backend, isCloudConfigured = true,
                outboxStore = RoomSyncOutboxStore { if (daoAvailable) db.syncDao() else null }
            )
            val repo = NotebookRepository(
                db.notebookDao(), db.accountingDao(), db.alertsDao(),
                onRecordChanged = { record ->
                    engine.enqueueEncrypted(record, dek, "dev", refreshStatus = false)
                },
                database = db
            )
            repo.saveNote("acc", dek, null, "اول", "NOTE", "متن")
            assertEquals(1, db.notebookDao().getNotesOnce("acc").size)
            assertEquals(1, db.syncDao().countOutbox("acc"))

            daoAvailable = false
            assertThrows { repo.saveNote("acc", dek, null, "دوم", "NOTE", "متن") }
            assertEquals(
                "second note must roll back when its outbox write fails",
                1, db.notebookDao().getNotesOnce("acc").size
            )
            assertEquals(1, db.syncDao().countOutbox("acc"))
        } finally {
            db.close()
        }
    }

    @Test
    fun `onTransactionCommitted fires once after commit and never on rollback`() = runBlocking {
        val db = newDb()
        try {
            val hook = SwitchableHook()
            var committedCount = 0
            var committedCountDuringHook = -1
            val repo = NotebookRepository(
                db.notebookDao(), db.accountingDao(), db.alertsDao(),
                onRecordChanged = { record ->
                    committedCountDuringHook = committedCount
                    hook.hook(record)
                },
                database = db,
                onTransactionCommitted = { committedCount++ }
            )
            repo.saveNote("acc", dek, null, "یادداشت", "NOTE", "متن")
            assertEquals(0, committedCountDuringHook)
            assertEquals(1, committedCount)

            hook.fail = true
            assertThrows { repo.saveNote("acc", dek, null, "دوم", "NOTE", "متن") }
            assertEquals("no committed callback on rollback", 1, committedCount)
        } finally {
            db.close()
        }
    }
}
