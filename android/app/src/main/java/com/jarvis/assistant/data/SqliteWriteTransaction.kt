package com.jarvis.assistant.data

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseLockedException
import android.os.Looper

/**
 * Pure, deterministic core coordinator for WAL-safe, nested-transaction-safe SQLite writes.
 *
 * Guarantees:
 * - Selects non-exclusive (`IMMEDIATE`) transactions when WAL is active, and exclusive
 *   `beginTransaction()` when rollback-journal mode is active (avoiding SQLITE_BUSY open
 *   transaction bugs on rollback-journal databases).
 * - Tracks `began = true` strictly AFTER `begin*()` succeeds, so `endTransaction()` is
 *   NEVER invoked if `begin*()` threw (preventing accidental termination of an outer
 *   nested transaction).
 * - Retries bounded times on `SQLiteDatabaseLockedException` during transaction acquisition
 *   ONLY when NOT already inside an outer transaction and NOT on the Main thread.
 * - Accepts injectable `isMainThread`, `sleeper`, and `isLockedException` hooks so JVM unit
 *   tests verify every branch deterministically with zero `Thread.sleep()` or Android mocks.
 */
object SqliteWriteTransaction {

    const val DEFAULT_MAX_ATTEMPTS: Int = 3
    private val RETRY_BACKOFF_MS: LongArray = longArrayOf(25L, 75L)

    fun <T> execute(
        walEnabled: Boolean,
        alreadyInTransaction: Boolean,
        beginNonExclusive: () -> Unit,
        beginExclusive: () -> Unit,
        setSuccessful: () -> Unit,
        endTransaction: () -> Unit,
        stillInTransaction: () -> Boolean,
        isLockedException: (Throwable) -> Boolean = { it is SQLiteDatabaseLockedException },
        isMainThread: () -> Boolean = ::defaultIsMainThread,
        sleeper: (Long) -> Unit = ::defaultSleep,
        maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
        block: () -> T
    ): T {
        val allowedAttempts = if (alreadyInTransaction || isMainThread()) {
            1
        } else {
            maxAttempts.coerceAtLeast(1)
        }

        var attempt = 0
        while (true) {
            var began = false
            try {
                if (walEnabled) {
                    beginNonExclusive()
                } else {
                    beginExclusive()
                }
                began = true
                val result = block()
                setSuccessful()
                return result
            } catch (t: Throwable) {
                if (!began && isLockedException(t) && attempt + 1 < allowedAttempts) {
                    val delayMs = RETRY_BACKOFF_MS.getOrElse(attempt) { RETRY_BACKOFF_MS.last() }
                    attempt++
                    sleeper(delayMs)
                    continue
                }
                throw t
            } finally {
                if (began && stillInTransaction()) {
                    endTransaction()
                }
            }
        }
    }

    private fun defaultIsMainThread(): Boolean {
        return try {
            val mainLooper = Looper.getMainLooper()
            mainLooper != null && Looper.myLooper() === mainLooper
        } catch (_: Throwable) {
            false
        }
    }

    private fun defaultSleep(delayMs: Long) {
        if (delayMs <= 0L) return
        try {
            Thread.sleep(delayMs)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }
}

/**
 * Convenience extension executing a WAL-safe, nested-transaction-safe SQLite write transaction.
 */
inline fun <T> SQLiteDatabase.runSafeWriteTransaction(
    maxAttempts: Int = SqliteWriteTransaction.DEFAULT_MAX_ATTEMPTS,
    crossinline block: SQLiteDatabase.() -> T
): T {
    val db = this
    return SqliteWriteTransaction.execute(
        walEnabled = runCatching { db.isWriteAheadLoggingEnabled }.getOrDefault(false),
        alreadyInTransaction = db.inTransaction(),
        beginNonExclusive = { db.beginTransactionNonExclusive() },
        beginExclusive = { db.beginTransaction() },
        setSuccessful = { db.setTransactionSuccessful() },
        endTransaction = { db.endTransaction() },
        stillInTransaction = { db.inTransaction() },
        maxAttempts = maxAttempts,
        block = { db.block() }
    )
}
