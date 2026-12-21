package org.vestifeed.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.execSQL

internal actual suspend fun openDatabaseConnection(
    driver: SQLiteDriver,
    path: String,
): SQLiteConnection = driver.open(path)

/**
 * How many [withTransaction] calls are currently on the stack per connection.
 * The browser is single-threaded, so a plain map is enough. The outermost call
 * on a connection owns its SQL transaction; a nested call joins it instead of
 * issuing a second `BEGIN`, which SQLite rejects with "cannot start a
 * transaction within a transaction". Keeping the depth per connection also
 * stops an async yield that starts a transaction on another connection from
 * joining the first connection's transaction.
 */
private val transactionDepths = mutableMapOf<SQLiteConnection, Int>()

internal actual suspend fun <T> withTransaction(conn: SQLiteConnection, block: suspend () -> T): T {
    val depth = transactionDepths[conn] ?: 0
    if (depth > 0) {
        transactionDepths[conn] = depth + 1
        conn.execSQL("SAVEPOINT vesti_nested;")
        try {
            val result = block()
            conn.execSQL("RELEASE vesti_nested;")
            return result
        } catch (e: Throwable) {
            try {
                conn.execSQL("ROLLBACK TO vesti_nested;")
                conn.execSQL("RELEASE vesti_nested;")
            } catch (_: Throwable) {
                // Ignored: the original exception is already on its way out.
            }
            throw e
        } finally {
            val remaining = (transactionDepths[conn] ?: 1) - 1
            if (remaining > 0) transactionDepths[conn] = remaining else transactionDepths.remove(conn)
        }
    }

    conn.execSQL("BEGIN TRANSACTION;")
    transactionDepths[conn] = 1
    try {
        val result = block()
        conn.execSQL("COMMIT;")
        return result
    } catch (e: Throwable) {
        try {
            conn.execSQL("ROLLBACK;")
        } catch (_: Throwable) {
            // Ignored: the original exception is already on its way out.
        }
        throw e
    } finally {
        transactionDepths.remove(conn)
    }
}
