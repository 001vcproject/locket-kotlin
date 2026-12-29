package com.example.core.data

import androidx.room.withTransaction

/**
 * Task B (atomic data+outbox): runs a repository mutation and its
 * sync-outbox enqueue in ONE Room transaction.
 *
 * Every repository write that emits a sync record goes through here, so
 * the data row and its encrypted outbox entry commit together or roll
 * back together. If the enqueue throws (missing DEK, closed database,
 * encryption failure) the data write is rolled back with it — a local
 * change can never silently exist without its sync record, and an
 * outbox entry can never point at a row that was rolled back.
 *
 * Nested calls join the already-open transaction instead of opening a
 * new one; [onTransactionCommitted] (sync-status refresh) fires only
 * after the OUTERMOST transaction commits, never inside it.
 *
 * [database] is nullable only as a unit-test seam for repositories
 * constructed from DAOs alone; production (AppContainer) always passes
 * the open encrypted database. With no database the block still runs
 * and the committed callback still fires, but there is no rollback.
 */
suspend fun <T> runAtomicMutation(
    database: LocketDatabase?,
    onTransactionCommitted: (suspend () -> Unit)? = null,
    block: suspend () -> T
): T {
    val db = database ?: run {
        val result = block()
        onTransactionCommitted?.invoke()
        return result
    }
    if (db.inTransaction()) return block()
    val result = db.withTransaction { block() }
    onTransactionCommitted?.invoke()
    return result
}
