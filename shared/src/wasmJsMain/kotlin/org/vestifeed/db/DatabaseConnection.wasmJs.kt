package org.vestifeed.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal actual suspend fun openDatabaseConnection(
    driver: SQLiteDriver,
    path: String,
): SQLiteConnection = driver.open(path)

/**
 * Per-connection transaction ownership. The browser's SQL calls suspend while
 * they round-trip to the SQLite worker, so two coroutines can otherwise
 * interleave inside one transaction. A nested call from the coroutine that
 * already owns the transaction joins it through a savepoint; any other
 * coroutine waits on [mutex] until the outer transaction completes.
 */
private class TransactionGate {
    val mutex = Mutex()
    var depth = 0
    var owner: Job? = null
}

private val transactionGates = mutableMapOf<SQLiteConnection, TransactionGate>()

private fun gateFor(conn: SQLiteConnection): TransactionGate =
    transactionGates.getOrPut(conn) { TransactionGate() }

internal actual suspend fun <T> withTransaction(conn: SQLiteConnection, block: suspend () -> T): T {
    val gate = gateFor(conn)
    val job = currentCoroutineContext()[Job]
    if (gate.depth > 0 && gate.owner === job) {
        val savepoint = "vesti_nested_${gate.depth}"
        conn.execSQL("SAVEPOINT $savepoint;")
        gate.depth++
        try {
            val result = block()
            conn.execSQL("RELEASE $savepoint;")
            return result
        } catch (e: Throwable) {
            withContext(NonCancellable) {
                try {
                    conn.execSQL("ROLLBACK TO $savepoint;")
                    conn.execSQL("RELEASE $savepoint;")
                } catch (_: Throwable) {
                    // Ignored: the original exception is already on its way out.
                }
            }
            throw e
        } finally {
            gate.depth--
        }
    }

    return gate.mutex.withLock {
        gate.owner = job
        gate.depth = 1
        try {
            conn.execSQL("BEGIN TRANSACTION;")
            val result = block()
            conn.execSQL("COMMIT;")
            result
        } catch (e: Throwable) {
            withContext(NonCancellable) {
                try {
                    conn.execSQL("ROLLBACK;")
                } catch (_: Throwable) {
                    // Ignored: the original exception is already on its way out.
                }
            }
            throw e
        } finally {
            gate.depth = 0
            gate.owner = null
        }
    }
}
