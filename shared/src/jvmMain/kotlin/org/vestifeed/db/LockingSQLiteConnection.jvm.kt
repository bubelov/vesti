/*
 * This file is duplicated verbatim in androidMain and jvmMain on purpose: it
 * implements `SQLiteConnection`, whose `prepare` (and `close`) are `suspend` in
 * the common API because the web driver is asynchronous, while both non-web
 * targets expose synchronous overrides. A common implementation therefore
 * cannot compile for any target — keep the two copies in step.
 */

package org.vestifeed.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import org.vestifeed.platform.PlatformLock

/**
 * Serializes every statement executed on a [SQLiteConnection].
 *
 * The app shares one connection between the UI's reads and the background
 * sync / OpenGraph-image writers, all of which run on the multi-threaded
 * `Dispatchers.IO`. Android renders query results into a `CursorWindow` that is
 * refilled lazily as the cursor advances; a write committed on another thread
 * between two refills changes the window's row count underneath the cursor, so
 * the next `step()`/`get*()` throws
 * `IllegalStateException: Couldn't read row N, col M from CursorWindow`.
 *
 * Holding [lock] for the whole lifetime of a prepared statement (from
 * [prepare] until the statement is closed) guarantees a read cursor can never
 * be interleaved with a concurrent write. The lock is reentrant, so a
 * statement prepared inside [transaction] (or any nested statement) does not
 * deadlock.
 *
 * The same lock also makes the app correct on drivers whose connections are
 * not thread-safe at all, e.g. `BundledSQLiteDriver` (which is why this lives
 * here instead of relying on `AndroidSQLiteDriver`'s advertised connection
 * pool).
 *
 * This is the only place that needs the platform lock: the bare wasm
 * connection is single-threaded and is returned unwrapped (see
 * `openDatabaseConnection`).
 */
internal class LockingSQLiteConnection(
    private val delegate: SQLiteConnection,
) : SQLiteConnection by delegate {

    private val lock = PlatformLock()

    override fun prepare(sql: String): SQLiteStatement {
        lock.lock()
        try {
            return LockingSQLiteStatement(delegate.prepare(sql), lock)
        } catch (t: Throwable) {
            lock.unlock()
            throw t
        }
    }

    override fun close() {
        lock.lock()
        try {
            delegate.close()
        } finally {
            lock.unlock()
        }
    }

    /**
     * How many [transaction] calls are currently on the stack. The outermost
     * call owns the SQL transaction; a nested call joins it instead of issuing
     * a second `BEGIN`, which SQLite rejects with "cannot start a transaction
     * within a transaction". Only mutated while [lock] is held, so concurrent
     * transactions on different threads still serialize.
     */
    private var transactionDepth = 0

    /**
     * Runs [block] as a single atomic unit that no other statement can
     * interleave with. Nested [prepare] calls re-enter [lock] and therefore
     * join the same transaction instead of deadlocking. Nested [transaction]
     * calls also join the outer transaction rather than starting their own.
     *
     * **The block must not suspend.** The signature is `suspend` only because
     * the wasm target's driver is asynchronous; [lock] itself is owned by a
     * thread (a `ReentrantLock` on JVM and Android), and everything reached
     * from here is synchronous on those targets. If a suspension point were
     * added inside the block, the coroutine could resume on another thread and
     * then block forever in `prepare()` on a lock the original thread still
     * holds. Callers must stay with the synchronous SQLite API they are given:
     * no `delay`, no network, no `yield`.
     */
    suspend fun <T> transaction(block: suspend () -> T): T {
        lock.lock()
        try {
            if (transactionDepth > 0) {
                delegate.execSQL("SAVEPOINT vesti_nested;")
                transactionDepth++
                try {
                    val result = block()
                    delegate.execSQL("RELEASE vesti_nested;")
                    return result
                } catch (e: Throwable) {
                    try {
                        delegate.execSQL("ROLLBACK TO vesti_nested;")
                        delegate.execSQL("RELEASE vesti_nested;")
                    } catch (_: Throwable) {
                        // Ignored: the original exception is already on its way out.
                    }
                    throw e
                } finally {
                    transactionDepth--
                }
            }

            delegate.execSQL("BEGIN TRANSACTION;")
            transactionDepth = 1
            try {
                val result = block()
                delegate.execSQL("COMMIT;")
                return result
            } catch (e: Throwable) {
                try {
                    delegate.execSQL("ROLLBACK;")
                } catch (_: Throwable) {
                    // Ignored: the original exception is already on its way out.
                }
                throw e
            } finally {
                transactionDepth = 0
            }
        } finally {
            lock.unlock()
        }
    }
}

/**
 * Runs [block] in a transaction.
 *
 * When the connection is a [LockingSQLiteConnection] this takes the
 * serialization lock for the whole transaction, so concurrent writers cannot
 * observe (or mutate) the in-flight state, and the block must not suspend
 * (see [LockingSQLiteConnection.transaction]). The fallback serves bare
 * connections (e.g. hand-built test doubles): they carry no per-connection
 * state to count depth with, so the fallback nests through a savepoint. A
 * nested call then joins the enclosing transaction instead of issuing a second
 * `BEGIN`, which SQLite rejects with "cannot start a transaction within a
 * transaction".
 */
internal suspend fun <T> SQLiteConnection.transaction(block: suspend () -> T): T {
    if (this is LockingSQLiteConnection) {
        return this.transaction(block)
    }
    // SQLite stacks savepoints that share a name and binds each control
    // statement to the most recent one, so one name works at any depth; the
    // outermost `RELEASE` is the commit.
    execSQL("SAVEPOINT vesti_transaction;")
    try {
        val result = block()
        execSQL("RELEASE vesti_transaction;")
        return result
    } catch (e: Throwable) {
        try {
            execSQL("ROLLBACK TO vesti_transaction;")
            execSQL("RELEASE vesti_transaction;")
        } catch (_: Throwable) {
            // Ignored: the original exception is already on its way out.
        }
        throw e
    }
}

private class LockingSQLiteStatement(
    private val delegate: SQLiteStatement,
    private val lock: PlatformLock,
) : SQLiteStatement by delegate {

    private var closed = false

    override fun close() {
        try {
            delegate.close()
        } finally {
            if (!closed) {
                closed = true
                lock.unlock()
            }
        }
    }
}
