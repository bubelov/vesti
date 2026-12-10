package org.vestifeed.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver

internal actual suspend fun openDatabaseConnection(
    driver: SQLiteDriver,
    path: String,
): SQLiteConnection = LockingSQLiteConnection(driver.open(path))

// Delegates to the connection's extension so the manual BEGIN/COMMIT fallback
// (used by bare, hand-built connections in tests) lives in exactly one place.
internal actual suspend fun <T> withTransaction(conn: SQLiteConnection, block: suspend () -> T): T =
    conn.transaction(block)
