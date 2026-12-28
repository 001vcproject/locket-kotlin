package com.example

import com.example.core.util.AppError
import com.example.core.util.AppErrorHandler
import com.example.core.util.AppResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M17: the shared error handler must present exactly the same Persian
 * message the old inline `emitToast(error.userMessageFa)` call sites did.
 */
class AppErrorHandlerTest {

    @Test
    fun `message is exactly userMessageFa`() {
        assertEquals(AppError.WrongCredentials.userMessageFa, AppErrorHandler.message(AppError.WrongCredentials))
        val validation = AppError.Validation("پیام آزمایشی")
        assertEquals("پیام آزمایشی", AppErrorHandler.message(validation))
    }

    @Test
    fun `show emits the exact message once`() {
        val emitted = mutableListOf<String>()
        AppErrorHandler.show(AppError.NetworkOffline) { emitted.add(it) }
        assertEquals(listOf(AppError.NetworkOffline.userMessageFa), emitted)
    }

    @Test
    fun `handle runs onOk and emits nothing for Ok`() {
        val emitted = mutableListOf<String>()
        var value: Int? = null
        val ok = AppErrorHandler.handle(AppResult.Ok(7), emit = { emitted.add(it) }) { value = it }
        assertTrue(ok)
        assertEquals(7, value)
        assertTrue(emitted.isEmpty())
    }

    @Test
    fun `handle shows error and runs onError for Err`() {
        val emitted = mutableListOf<String>()
        var seen: AppError? = null
        val ok = AppErrorHandler.handle(
            AppResult.Err(AppError.RateLimited),
            emit = { emitted.add(it) },
            onError = { seen = it }
        ) { }
        assertFalse(ok)
        assertEquals(listOf(AppError.RateLimited.userMessageFa), emitted)
        assertEquals(AppError.RateLimited, seen)
    }
}
