package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.crypto.InMemoryKeystoreProvider
import com.example.core.crypto.PinLockManager
import com.example.core.util.JalaliDate
import com.example.core.util.PickedFileReader
import com.example.modules.notebook.NotebookRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream

/**
 * Regression tests for Phase 4 of the Claude audit
 * (L-01 partial, L-02 partial, L-03, L-04). Workflow/dependency/icon-size
 * items are verified by CI itself; the runtime behaviour is covered here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase4LowFixesTest {

    // ---- L-04: lockout boot-count arithmetic ----

    @Test
    fun `L-04 reboot preserves full lockout penalty`() {
        // Same elapsed values, but boot count changed -> full penalty kept,
        // even though elapsedRealtime restarted near zero after reboot.
        assertEquals(
            60_000L,
            PinLockManager.lockoutRemainingAfter(
                storedRemainingMs = 60_000L,
                lastElapsedMs = 86_400_000L,
                nowElapsedMs = 5_000L,
                storedBootCount = 7,
                currentBootCount = 8
            )
        )
        // Even if the post-reboot elapsed clock somehow looks larger.
        assertEquals(
            60_000L,
            PinLockManager.lockoutRemainingAfter(
                storedRemainingMs = 60_000L,
                lastElapsedMs = 1_000L,
                nowElapsedMs = 999_000L,
                storedBootCount = 7,
                currentBootCount = 8
            )
        )
    }

    @Test
    fun `L-04 same boot counts down by monotonic elapsed only`() {
        assertEquals(
            45_000L,
            PinLockManager.lockoutRemainingAfter(
                storedRemainingMs = 60_000L,
                lastElapsedMs = 100_000L,
                nowElapsedMs = 115_000L,
                storedBootCount = 7,
                currentBootCount = 7
            )
        )
        assertEquals(
            0L,
            PinLockManager.lockoutRemainingAfter(
                storedRemainingMs = 60_000L,
                lastElapsedMs = 100_000L,
                nowElapsedMs = 200_000L,
                storedBootCount = 7,
                currentBootCount = 7
            )
        )
        // Legacy record without a boot count: elapsed heuristic still applies.
        assertEquals(
            60_000L,
            PinLockManager.lockoutRemainingAfter(
                storedRemainingMs = 60_000L,
                lastElapsedMs = 100_000L,
                nowElapsedMs = 5_000L,
                storedBootCount = -1,
                currentBootCount = -1
            )
        )
    }

    @Test
    fun `L-04 failed attempts persist across manager instances with boot count`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("locket_lock_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
        val pinLock = PinLockManager(context, InMemoryKeystoreProvider(), pinKdfIterations = 1_000)
        assertTrue(pinLock.setPin("123456").isOk)
        repeat(3) { pinLock.verifyPin("000000") }
        assertEquals(3, pinLock.failedAttempts)
        assertTrue(pinLock.remainingLockoutMs() > 0L)

        // A fresh instance (process restart) sees the committed counters,
        // including the recorded boot count.
        val restarted = PinLockManager(context, InMemoryKeystoreProvider(), pinKdfIterations = 1_000)
        assertEquals(3, restarted.failedAttempts)
        assertTrue(restarted.remainingLockoutMs() > 0L)
        val prefs = context.getSharedPreferences("locket_lock_prefs", Context.MODE_PRIVATE)
        assertTrue(prefs.contains("lockout_boot_count"))
        assertTrue(prefs.contains("failed_attempts"))
    }

    // ---- L-04: installment count cap ----

    @Test
    fun `L-04 installment schedule is capped and stays exact`() {
        val schedule = NotebookRepository.buildExactInstallmentSchedule(
            totalRial = 360_000_001L,
            count = 100_000,
            firstDueDate = JalaliDate(1405, 1, 1)
        )
        assertEquals(NotebookRepository.MAX_INSTALLMENT_COUNT, schedule.size)
        assertEquals(360, NotebookRepository.MAX_INSTALLMENT_COUNT)
        assertEquals(360_000_001L, schedule.sumOf { it.amountRial })
        // Normal counts are untouched.
        val normal = NotebookRepository.buildExactInstallmentSchedule(
            totalRial = 120_000L,
            count = 12,
            firstDueDate = JalaliDate(1405, 1, 1)
        )
        assertEquals(12, normal.size)
        assertEquals(120_000L, normal.sumOf { it.amountRial })
    }

    // ---- L-04: picked-file size cap ----

    @Test
    fun `L-04 picked file reader enforces byte cap while streaming`() {
        val persian = "پیامک بانکی".repeat(100)
        val bytes = persian.toByteArray(Charsets.UTF_8)
        assertEquals(
            persian,
            PickedFileReader.readTextLimited(ByteArrayInputStream(bytes), bytes.size)
        )
        try {
            PickedFileReader.readTextLimited(ByteArrayInputStream(bytes), bytes.size - 1)
            fail("oversized picked file must be rejected")
        } catch (expected: PickedFileReader.FileTooLargeException) {
            assertEquals(bytes.size - 1, expected.maxBytes)
        }
        // Caps are the documented ones used by the two pickers.
        assertEquals(4 * 1024 * 1024, PickedFileReader.MAX_SMS_TEXT_BYTES)
        assertEquals(16 * 1024 * 1024, PickedFileReader.MAX_BACKUP_BYTES)
    }

    // ---- L-03: vector monochrome icon exists as a drawable resource ----

    @Test
    fun `L-03 monochrome launcher icon is a real drawable resource`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val id = context.resources.getIdentifier(
            "ic_launcher_monochrome", "drawable", context.packageName
        )
        assertNotEquals(0, id)
        assertEquals(R.drawable.ic_launcher_monochrome, id)
    }
}
