package com.example

import android.app.Activity
import android.app.Application
import android.content.Context
import android.view.WindowManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.account.LocalMockBackend
import com.example.core.data.BankTransactionEntity
import com.example.core.data.CategoryEntity
import com.example.core.data.LocketDatabase
import com.example.core.data.NoteEntity
import com.example.core.data.ReminderEntity
import com.example.core.data.VaultItemEntity
import com.example.core.notifications.LocketNotifications
import com.example.core.util.JalaliCalendar
import com.example.core.util.JalaliDate
import com.example.modules.accounting.CategoryKind
import com.example.modules.accounting.DefaultCategories
import com.example.modules.notebook.NotebookRepository
import com.example.modules.notebook.RecurrenceSpec
import com.example.modules.notebook.ReminderKind
import com.example.modules.notebook.ReminderOccurrence
import com.example.modules.notebook.ReminderRecurrence
import com.example.modules.notebook.ReminderScheduler
import com.example.ui.GlobalSearch
import com.example.ui.LocketViewModel
import com.example.ui.components.SecureWindowFlagController
import com.example.ui.effectiveSetupStep
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Regression tests for Phase 1 of the Claude audit (C-01…C-06 + H-03).
 * Each test names the finding it guards.
 */
@RunWith(RobolectricTestRunner::class)
class Phase1CriticalFixesTest {

    private fun newInMemoryDb(): LocketDatabase {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        return Room.inMemoryDatabaseBuilder(ctx, LocketDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    private fun reminder(
        id: String = "rem_${UUID.randomUUID()}",
        date: JalaliDate,
        hour: Int = 8,
        minute: Int = 0,
        recurrence: String = "DAILY",
        anchorDay: Int = date.day,
        kind: ReminderKind = ReminderKind.MEDICATION,
        customDays: Int = 0
    ): ReminderEntity {
        val trigger = JalaliCalendar.toEpochMillis(date, hour, minute, 0)
        return ReminderEntity(
            id = id,
            accountId = "acc_phase1",
            title = "داروی روزانه",
            reminderType = kind.id,
            targetJalaliYear = date.year,
            targetJalaliMonth = date.month,
            targetJalaliDay = date.day,
            anchorDay = anchorDay,
            hourOfDay = hour,
            minuteOfHour = minute,
            recurrence = recurrence,
            customIntervalDays = customDays,
            nextTriggerAt = trigger,
            createdAt = trigger,
            updatedAt = trigger
        )
    }

    // ---- C-03: category kind vs transaction direction ----

    @Test
    fun `C-03 income and expense categories map from tx direction`() {
        val cats = DefaultCategories.createDefaults("acc", 0L) +
            CategoryEntity("hidden_exp", "acc", "مخفی", "EXPENSE", hidden = true, updatedAt = 0L)

        val income = DefaultCategories.categoriesForDirection(cats, "IN")
        assertTrue(income.any { it.kind == "INCOME" })
        assertTrue(income.any { it.kind == "NEUTRAL" })
        assertFalse(income.any { it.kind == "EXPENSE" })

        val expense = DefaultCategories.categoriesForDirection(cats, "OUT")
        assertTrue(expense.any { it.kind == "EXPENSE" })
        assertTrue(expense.any { it.kind == "NEUTRAL" })
        assertFalse(expense.any { it.kind == "INCOME" })
        assertFalse(expense.any { it.id == "hidden_exp" })

        val neutral = DefaultCategories.categoriesForDirection(cats, "NEUTRAL")
        assertTrue(neutral.isNotEmpty())
        assertTrue(neutral.all { it.kind == "NEUTRAL" })

        assertEquals(CategoryKind.INCOME, CategoryKind.forTxDirection("IN"))
        assertEquals(CategoryKind.EXPENSE, CategoryKind.forTxDirection("OUT"))
        assertNull(CategoryKind.forTxDirection("BOGUS"))
        assertTrue(DefaultCategories.categoriesForDirection(cats, "BOGUS").isEmpty())
    }

    // ---- C-01: setup wizard dead-end after process death ----

    @Test
    fun `C-01 incomplete setup without DEK routes back to account step`() {
        // Steps 2 (recovery), 3 (PIN, incl. biometric offer) and 4 (import)
        // all need the in-memory DEK.
        for (step in listOf(2, 3, 4)) {
            assertEquals(1, effectiveSetupStep(step, setupCompleted = false, hasDekInMemory = false))
            assertEquals(step, effectiveSetupStep(step, setupCompleted = false, hasDekInMemory = true))
        }
        assertEquals(0, effectiveSetupStep(0, setupCompleted = false, hasDekInMemory = false))
        assertEquals(1, effectiveSetupStep(1, setupCompleted = false, hasDekInMemory = false))
        assertEquals(4, effectiveSetupStep(4, setupCompleted = true, hasDekInMemory = false))
    }

    @Test
    fun `C-01 recreated ViewModel at steps 2 and 3 returns to account and sign-in regenerates recovery key`() {
        val app = ApplicationProvider.getApplicationContext<Application>() as LocketApplication
        // Never register against the live Supabase project from tests:
        // that would consume the owner's first-admin bootstrap.
        app.overrideContainerForTests(
            com.example.core.di.AppContainer(app, forceLocalBackend = true)
        )
        val store = app.container.settingsStore
        val email = "phase1_${UUID.randomUUID()}@example.test"
        val password = "StrongPass99"
        val (session, originalRecoveryKey) = runBlocking {
            app.container.authPort.register(email, password, "کاربر تست", null, "TestPhone")
                .getOrNull()!!
        }

        for (persistedStep in listOf(2, 3)) {
            store.update {
                it.copy(
                    setupCompleted = false,
                    setupStepIndex = persistedStep,
                    activeAccountId = session.profile.id
                )
            }
            // Process death: a brand-new ViewModel has no DEK in memory.
            val vm = LocketViewModel(app)
            assertNull(vm.activeDek.value)
            assertEquals(
                "step $persistedStep must route back to account step",
                1, store.settings.value.setupStepIndex
            )

            val latch = CountDownLatch(1)
            val error = AtomicReference<Any?>(null)
            vm.signInLocalAccount(email, password) { err ->
                error.set(err)
                latch.countDown()
            }
            assertTrue(latch.await(15, TimeUnit.SECONDS))
            assertNull("sign-in must succeed, got ${error.get()}", error.get())
            // A fresh recovery key is generated, re-wrapped and shown at step 2.
            assertNotNull(vm.pendingRecoveryKey.value)
            assertNotEquals(originalRecoveryKey, vm.pendingRecoveryKey.value)
            assertEquals(2, store.settings.value.setupStepIndex)

            vm.confirmRecoveryKeySaved()
            assertEquals(3, store.settings.value.setupStepIndex)
            assertNull(vm.pendingRecoveryKey.value)
        }
    }

    @Test
    fun `C-01 regenerated recovery key invalidates the old one and preserves the DEK`() = runBlocking {
        val tempDir: File = Files.createTempDirectory("locket_phase1_test").toFile()
        try {
            val backend = LocalMockBackend(tempDir, kdfIterations = 2_000)
            val (session, oldKey) = backend.register(
                "regen@example.test", "StrongPass99", "سارا", null, "TestPhone"
            ).getOrNull()!!

            val newKey = backend.regenerateRecoveryKey(session.profile.id, session.dek)
                .getOrNull()!!
            assertNotEquals(oldKey, newKey)

            assertFalse(
                backend.resetPasswordWithRecoveryKey("regen@example.test", oldKey, "NewPass12345").isOk
            )
            val recovered = backend.resetPasswordWithRecoveryKey(
                "regen@example.test", newKey, "NewPass12345"
            )
            assertTrue(recovered.isOk)
            assertArrayEquals(session.dek, recovered.getOrNull()!!.dek)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // ---- C-02 + H-03: recurring reminders while locked / no double advance ----

    @Test
    fun `C-02 daily medication keeps recurring while DB is locked`() {
        val day1 = JalaliDate(1405, 1, 10)
        val rem = reminder(date = day1)
        val t1 = rem.nextTriggerAt
        var entry = LocketNotifications.entryForReminder(rem, nowMillis = t1 - 60_000L)
        assertEquals(t1, entry.triggerAtMillis)
        assertTrue(entry.exemptFromQuietHours) // medication

        // Fire day 1 while locked: alert, arm day 2, current stays day 1 (due).
        val (afterDay1, notify1) = LocketNotifications.transitionOnFire(
            entry, firedOccurrenceTriggerAtMillis = t1, isSnooze = false, nowMillis = t1
        )
        assertTrue(notify1)
        assertEquals(t1, afterDay1.occurrenceTriggerAtMillis)
        val day2Trigger = JalaliCalendar.toEpochMillis(JalaliDate(1405, 1, 11), 8, 0, 0)
        assertEquals(day2Trigger, afterDay1.triggerAtMillis)
        entry = afterDay1

        // Fire day 2 while still locked: occurrence advances exactly once, arm day 3.
        val (afterDay2, notify2) = LocketNotifications.transitionOnFire(
            entry, firedOccurrenceTriggerAtMillis = day2Trigger, isSnooze = false,
            nowMillis = day2Trigger
        )
        assertTrue(notify2)
        assertEquals(day2Trigger, afterDay2.occurrenceTriggerAtMillis)
        assertEquals(
            JalaliCalendar.toEpochMillis(JalaliDate(1405, 1, 12), 8, 0, 0),
            afterDay2.triggerAtMillis
        )

        // A stale duplicate fire for day 1 must not alert or move anything.
        val (afterStale, notifyStale) = LocketNotifications.transitionOnFire(
            afterDay2, firedOccurrenceTriggerAtMillis = t1, isSnooze = false,
            nowMillis = day2Trigger
        )
        assertFalse(notifyStale)
        assertEquals(afterDay2, afterStale)
    }

    @Test
    fun `C-02 monthly Jalali recurrence preserves anchor day while locked`() {
        val spec = RecurrenceSpec(recurrence = "MONTHLY_JALALI", anchorDay = 31, hourOfDay = 9)
        var occ = spec.occurrence(JalaliDate(1404, 6, 31))
        occ = spec.nextOccurrence(occ)!!
        assertEquals(JalaliDate(1404, 7, 30), occ.date) // short month clamps
        // Walk to Farvardin: anchor 31 must come back, not drift to 30/29.
        repeat(6) { occ = spec.nextOccurrence(occ)!! }
        assertEquals(JalaliDate(1405, 1, 31), occ.date)
    }

    @Test
    fun `C-02 catch-up lands on latest due occurrence and arms the next`() {
        val day0 = JalaliDate(1405, 2, 1)
        val rem = reminder(date = day0)
        val entry = LocketNotifications.entryForReminder(
            rem, nowMillis = rem.nextTriggerAt - 60_000L
        )
        val day5Trigger = JalaliCalendar.toEpochMillis(JalaliDate(1405, 2, 6), 8, 0, 0)
        val caughtUp = LocketNotifications.catchUpEntry(entry, nowMillis = day5Trigger + 3_600_000L)
        assertEquals(day5Trigger, caughtUp.occurrenceTriggerAtMillis)
        assertEquals(
            JalaliCalendar.toEpochMillis(JalaliDate(1405, 2, 7), 8, 0, 0),
            caughtUp.triggerAtMillis
        )
    }

    @Test
    fun `H-03 snooze fire never advances the recurrence`() {
        val day1 = JalaliDate(1405, 3, 10)
        val rem = reminder(date = day1).copy(snoozedUntil = 0L)
        val t1 = rem.nextTriggerAt
        val snoozeAt = t1 + 3_600_000L
        val entry = LocketNotifications.entryForReminder(
            rem.copy(snoozedUntil = snoozeAt), nowMillis = t1
        )
        assertEquals(snoozeAt, entry.snoozeTriggerAtMillis)
        // Main alarm already arms the next occurrence, separate from snooze.
        assertEquals(
            JalaliCalendar.toEpochMillis(JalaliDate(1405, 3, 11), 8, 0, 0),
            entry.triggerAtMillis
        )

        val (afterSnooze, notify) = LocketNotifications.transitionOnFire(
            entry, firedOccurrenceTriggerAtMillis = t1, isSnooze = true, nowMillis = snoozeAt
        )
        assertTrue(notify)
        assertEquals(t1, afterSnooze.occurrenceTriggerAtMillis)
        assertEquals(entry.triggerAtMillis, afterSnooze.triggerAtMillis)
        assertEquals(0L, afterSnooze.snoozeTriggerAtMillis)
    }

    @Test
    fun `H-03 snooze and done do not double-advance an occurrence`() = runBlocking {
        val db = newInMemoryDb()
        try {
            val scheduled = mutableListOf<ReminderEntity>()
            val scheduler = object : ReminderScheduler {
                override fun schedule(reminder: ReminderEntity) { scheduled.add(reminder) }
                override fun cancel(reminderId: String) = Unit
            }
            val repo = NotebookRepository(
                db.notebookDao(), db.accountingDao(), db.alertsDao(),
                reminderScheduler = scheduler
            )
            val today = JalaliCalendar.today()
            val yesterday = JalaliCalendar.addDays(today, -1)
            val rem = reminder(date = yesterday, hour = 23, minute = 59)
            db.notebookDao().upsertReminder(rem)

            // Snooze: target and occurrence trigger stay put.
            val snoozed = repo.snoozeReminder(rem, 60)
            assertEquals(yesterday.day, snoozed.targetJalaliDay)
            assertEquals(rem.nextTriggerAt, snoozed.nextTriggerAt)
            assertNotNull(snoozed.snoozedUntil)

            // Done (from the pre-snooze snapshot): advances exactly one day.
            val done = repo.completeOrAdvanceReminder(rem)
            assertEquals(today, JalaliDate(done.targetJalaliYear, done.targetJalaliMonth, done.targetJalaliDay))
            assertNull(done.snoozedUntil)

            // Done again with the same stale snapshot: no second advance.
            val doneAgain = repo.completeOrAdvanceReminder(rem)
            assertEquals(done.targetJalaliDay, doneAgain.targetJalaliDay)
            assertEquals(done.nextTriggerAt, doneAgain.nextTriggerAt)
            assertEquals(done.version, doneAgain.version)
        } finally {
            db.close()
        }
    }

    @Test
    fun `C-02 reconcile on unlock catches up overdue recurring reminder`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = newInMemoryDb()
        val remId = "rem_reconcile_${UUID.randomUUID()}"
        try {
            val today = JalaliCalendar.today()
            val threeDaysAgo = JalaliCalendar.addDays(today, -3)
            val rem = reminder(id = remId, date = threeDaysAgo, hour = 23, minute = 59)
            db.notebookDao().upsertReminder(rem)

            LocketNotifications.reconcileAllAlarmsFromDb(ctx, db)

            val stored = db.notebookDao().findReminderById(remId)!!
            val yesterday = JalaliCalendar.addDays(today, -1)
            assertEquals(
                yesterday,
                JalaliDate(stored.targetJalaliYear, stored.targetJalaliMonth, stored.targetJalaliDay)
            )
            val entry = LocketNotifications.readAlarmIndexEntry(ctx, remId)!!
            assertEquals(
                JalaliCalendar.toEpochMillis(today, 23, 59, 0),
                entry.triggerAtMillis
            )
            assertEquals(stored.nextTriggerAt, entry.occurrenceTriggerAtMillis)
        } finally {
            LocketNotifications.cancelReminderAlarm(ctx, remId)
            db.close()
        }
    }

    @Test
    fun `C-02 alarm index round-trips recurrence and stays free of sensitive text`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val remId = "rem_index_${UUID.randomUUID()}"
        try {
            val future = JalaliCalendar.addDays(JalaliCalendar.today(), 2)
            val rem = reminder(id = remId, date = future, recurrence = "MONTHLY_JALALI")
            LocketNotifications.scheduleReminderAlarm(ctx, rem)

            val raw = ctx.getSharedPreferences("locket_alarm_index_v1", Context.MODE_PRIVATE)
                .getString(remId, null)!!
            assertFalse(raw.contains("داروی"))
            val entry = LocketNotifications.parseAlarmIndexEntry(remId, raw)!!
            assertEquals("MONTHLY_JALALI", entry.recurrence)
            assertEquals(rem.nextTriggerAt, entry.triggerAtMillis)
            assertEquals(rem.nextTriggerAt, entry.occurrenceTriggerAtMillis)
            assertTrue(entry.nextOccurrenceTriggerAtMillis > entry.occurrenceTriggerAtMillis)

            // Legacy v1 entries still parse (recurrence rebuilt on unlock).
            val legacy = LocketNotifications.parseAlarmIndexEntry(remId, "123456|1")!!
            assertEquals(123456L, legacy.triggerAtMillis)
            assertTrue(legacy.exemptFromQuietHours)
            assertNull(legacy.currentOccurrence())
        } finally {
            LocketNotifications.cancelReminderAlarm(ctx, remId)
        }
    }

    @Test
    fun `C-02 locked fire arms next occurrence in the index`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val remId = "rem_locked_${UUID.randomUUID()}"
        try {
            val tomorrow = JalaliCalendar.addDays(JalaliCalendar.today(), 1)
            val rem = reminder(id = remId, date = tomorrow)
            LocketNotifications.scheduleReminderAlarm(ctx, rem)

            val notify = LocketNotifications.applyLockedFire(
                ctx, remId,
                firedOccurrenceTriggerAtMillis = rem.nextTriggerAt,
                isSnooze = false,
                nowMillis = rem.nextTriggerAt
            )
            assertTrue(notify)
            val entry = LocketNotifications.readAlarmIndexEntry(ctx, remId)!!
            assertEquals(rem.nextTriggerAt, entry.occurrenceTriggerAtMillis)
            assertTrue(entry.triggerAtMillis > rem.nextTriggerAt)
        } finally {
            LocketNotifications.cancelReminderAlarm(ctx, remId)
        }
    }

    // ---- C-04: FLAG_SECURE ref counting ----

    @Test
    fun `C-04 leaving Vault keeps FLAG_SECURE while global protection is on`() {
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val window = controller.get().window
        fun flagSet(): Boolean =
            window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        try {
            SecureWindowFlagController.acquire(window) // global setting (MainActivity)
            assertTrue(flagSet())
            SecureWindowFlagController.acquire(window) // Vault / Lock nested effect
            SecureWindowFlagController.release(window) // leaving Vault
            assertTrue("flag must survive nested dispose", flagSet())
            assertEquals(1, SecureWindowFlagController.refCount(window))
            SecureWindowFlagController.release(window) // global setting off
            assertFalse(flagSet())
            assertEquals(0, SecureWindowFlagController.refCount(window))
        } finally {
            while (SecureWindowFlagController.refCount(window) > 0) {
                SecureWindowFlagController.release(window)
            }
            controller.destroy()
        }
    }

    // ---- C-06: global search without visiting tabs ----

    @Test
    fun `C-06 search finds notes reminders and vault items from DAO reads`() = runBlocking {
        val db = newInMemoryDb()
        try {
            val accId = "acc_search"
            val now = System.currentTimeMillis()
            db.notebookDao().upsertNote(
                NoteEntity(
                    id = "note1", accountId = accId, title = "خرید داروخانه",
                    noteType = "NOTE", bodyEncrypted = "cipher", bodyIv = "iv",
                    createdAt = now, updatedAt = now
                )
            )
            db.notebookDao().upsertReminder(
                reminder(date = JalaliCalendar.today()).copy(
                    id = "rem_search", accountId = accId, title = "تمدید بیمه دارو"
                )
            )
            db.vaultDao().upsertItem(
                VaultItemEntity(
                    id = "vault1", accountId = accId, itemKind = "LOGIN",
                    title = "داروخانه آنلاین", usernameOrLabel = "user@example.test",
                    websiteOrApp = "example.test",
                    secretEncrypted = "cipher", secretIv = "iv",
                    createdAt = now, updatedAt = now
                )
            )
            db.accountingDao().upsertTransaction(
                BankTransactionEntity(
                    id = "tx1", accountId = accId, bankAccountId = "ba1", bankId = "mellat",
                    fingerprint = "fp1", direction = "OUT", amountRial = 100_000L,
                    occurredAt = now, arrivalAt = now, txType = "POS", channel = "خرید",
                    merchantOrCounterparty = "داروخانه مرکزی",
                    createdAt = now, updatedAt = now
                )
            )

            // No tab was ever visited: no StateFlow collection, DAO one-shots only.
            val hits = GlobalSearch.search(
                query = "دارو",
                transactions = db.accountingDao().getTransactionsOnce(accId),
                notes = db.notebookDao().getNotesOnce(accId),
                reminders = db.notebookDao().getRemindersOnce(accId),
                vaultItems = db.vaultDao().getVaultItemsOnce(accId),
                hideAmounts = false
            )
            assertTrue(hits.any { it.moduleLabel == "دفترچه" && it.title == "خرید داروخانه" })
            assertTrue(hits.any { it.moduleLabel == "یادآور" })
            assertTrue(hits.any { it.moduleLabel == "گاوصندوق" })
            assertTrue(hits.any { it.moduleLabel == "حسابداری" })

            // Vault secrets are never searchable.
            val secretHits = GlobalSearch.search(
                query = "cipher",
                transactions = emptyList(),
                notes = emptyList(),
                reminders = emptyList(),
                vaultItems = db.vaultDao().getVaultItemsOnce(accId),
                hideAmounts = false
            )
            assertTrue(secretHits.isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun `recurrence occurrence trigger ignores legacy snooze-overwritten trigger`() {
        val date = JalaliDate(1405, 4, 15)
        val rem = reminder(date = date)
        val snoozeAt = rem.nextTriggerAt + 7_200_000L
        val legacy = rem.copy(snoozedUntil = snoozeAt, nextTriggerAt = snoozeAt)
        assertEquals(rem.nextTriggerAt, ReminderRecurrence.occurrenceTriggerAt(legacy))
        val occ: ReminderOccurrence = ReminderRecurrence.currentOccurrence(legacy)
        assertEquals(date, occ.date)
    }
}
