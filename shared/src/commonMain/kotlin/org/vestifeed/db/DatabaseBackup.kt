package org.vestifeed.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.use

// The SQLite fundamental datatype codes returned by SQLiteStatement.getColumnType.
private const val SQLITE_DATA_INTEGER = 1
private const val SQLITE_DATA_FLOAT = 2
private const val SQLITE_DATA_TEXT = 3
private const val SQLITE_DATA_BLOB = 4
private const val SQLITE_DATA_NULL = 5

private class DumpObject(
    val type: String,
    val name: String,
    val sql: String,
)

/**
 * Serialises the whole database as a self-contained SQL script: every table,
 * its rows, the indexes and the schema version.
 *
 * The script is meant to be a complete local backup, so it carries every
 * column as-is, including credentials stored in `conf`. Anyone restoring or
 * uploading it should treat the file as sensitive.
 *
 * Rows are written as individual `INSERT` statements with every value encoded
 * as an SQL literal, which keeps the dump portable across the JVM, Android and
 * wasm SQLite builds and readable (and restorable) with the standard `sqlite3`
 * shell as well as Vesti itself.
 */
internal suspend fun dumpDatabaseSql(conn: SQLiteConnection): String {
    val objects = conn.prepare(
        """
        SELECT type, name, sql FROM sqlite_master
        WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%'
        ORDER BY CASE type
            WHEN 'table' THEN 0
            WHEN 'index' THEN 1
            WHEN 'trigger' THEN 2
            WHEN 'view' THEN 3
            ELSE 4
        END, name;
        """
    ).use { stmt ->
        buildList {
            while (stmt.step()) {
                add(DumpObject(stmt.getText(0), stmt.getText(1), stmt.getText(2)))
            }
        }
    }

    val version = conn.prepare("SELECT user_version FROM pragma_user_version;").use { stmt ->
        if (stmt.step()) stmt.getInt(0) else 0
    }

    val tables = objects.filter { it.type == "table" }
    val others = objects.filter { it.type != "table" }

    return buildString {
        append("-- Vesti database backup\n")
        append("-- Schema version: ").append(version).append('\n')
        append("PRAGMA foreign_keys=OFF;\n")
        append("BEGIN TRANSACTION;\n")

        for (table in tables) {
            appendSqlStatement(table.sql)
        }
        for (table in tables) {
            dumpTable(conn, table.name, this)
        }
        for (other in others) {
            appendSqlStatement(other.sql)
        }

        append("PRAGMA user_version=").append(version).append(";\n")
        append("COMMIT;\n")
    }
}

/**
 * A timestamped `.sql.gz` file name for a backup, in UTC so it sorts in
 * wall-clock order regardless of the device's time zone. The platform save
 * layer gzips the SQL text under this name.
 */
fun databaseBackupFileName(now: Instant = Clock.System.now()): String {
    val iso = now.toString()
    val date = iso.substring(0, 10).replace("-", "")
    val time = iso.substring(11, 19).replace(":", "")
    return "vesti-backup-$date-$time.sql.gz"
}

/** A validated backup script ready to execute, with its declared schema version. */
internal class ParsedBackup(
    val schemaVersion: Int,
    val statements: List<String>,
)

private val USER_VERSION = Regex("""^PRAGMA\s+user_version\s*=\s*(\d+)$""", RegexOption.IGNORE_CASE)
private val ALLOWED_STATEMENT =
    Regex("""^(CREATE\s+(UNIQUE\s+)?(TABLE|INDEX|TRIGGER|VIEW)|INSERT\s+INTO)\b""", RegexOption.IGNORE_CASE)

/**
 * Parses a script produced by [dumpDatabaseSql] (or a standard SQLite dump of
 * Vesti's schema) into executable statements after checking its marker and
 * schema version. Only schema/data statements are accepted; transaction
 * wrappers, pragmas and anything that could reach outside the database are
 * rejected or skipped.
 */
internal fun parseBackupSql(sql: String): ParsedBackup {
    require(sql.lineSequence().any { it.trim() == "-- Vesti database backup" }) {
        "This file is not a Vesti database backup"
    }

    var schemaVersion: Int? = null
    val statements = mutableListOf<String>()
    for (raw in splitSqlStatements(sql)) {
        val statement = raw.trim()
        if (statement.isEmpty()) continue
        val upper = statement.uppercase()
        when {
            upper.startsWith("PRAGMA FOREIGN_KEYS") -> continue
            upper.startsWith("PRAGMA USER_VERSION") -> {
                schemaVersion = USER_VERSION.matchEntire(statement)?.groupValues?.get(1)?.toIntOrNull()
                    ?: error("Invalid schema version in backup")
                continue
            }
            upper == "BEGIN" || upper == "BEGIN TRANSACTION" || upper == "BEGIN IMMEDIATE" ||
                upper == "COMMIT" || upper == "END" || upper == "END TRANSACTION" -> continue
            ALLOWED_STATEMENT.containsMatchIn(statement) -> statements.add(statement)
            else -> error("Unsupported statement in backup: ${statement.take(48)}")
        }
    }

    require(statements.any { it.startsWith("CREATE TABLE", ignoreCase = true) }) {
        "The backup contains no tables"
    }
    val version = schemaVersion ?: error("The backup does not declare a schema version")
    require(version > 0) { "Invalid schema version in backup: $version" }
    return ParsedBackup(version, statements)
}

/**
 * Splits a SQL script into statements. Semicolons inside string literals or
 * quoted identifiers do not end a statement, doubled quotes stay inside the
 * literal, and `--` line comments are stripped.
 */
private fun splitSqlStatements(sql: String): List<String> {
    val statements = mutableListOf<String>()
    val current = StringBuilder()
    var inSingle = false
    var inDouble = false
    var i = 0
    while (i < sql.length) {
        val c = sql[i]
        if (!inSingle && !inDouble && c == '-' && i + 1 < sql.length && sql[i + 1] == '-') {
            while (i < sql.length && sql[i] != '\n') i++
            current.append('\n')
            continue
        }
        if (c == '\'' && !inDouble) {
            if (inSingle && i + 1 < sql.length && sql[i + 1] == '\'') {
                current.append("''")
                i += 2
                continue
            }
            inSingle = !inSingle
        } else if (c == '"' && !inSingle) {
            if (inDouble && i + 1 < sql.length && sql[i + 1] == '"') {
                current.append("\"\"")
                i += 2
                continue
            }
            inDouble = !inDouble
        } else if (!inSingle && !inDouble && c == ';') {
            val statement = current.toString().trim()
            if (statement.isNotEmpty()) statements.add(statement)
            current.clear()
            i++
            continue
        }
        current.append(c)
        i++
    }
    val tail = current.toString().trim()
    if (tail.isNotEmpty()) statements.add(tail)
    return statements
}

/**
 * Drops every user table, view and trigger from [conn], leaving the schema
 * empty for [dumpDatabaseSql]'s script to recreate. Must run inside the restore
 * transaction so a failed restore rolls the old database back.
 */
internal suspend fun dropAllObjects(conn: SQLiteConnection) {
    val objects = conn.prepare(
        """
        SELECT type, name FROM sqlite_master
        WHERE name NOT LIKE 'sqlite_%' AND type IN ('view', 'trigger', 'table');
        """
    ).use { stmt ->
        buildList {
            while (stmt.step()) add(stmt.getText(0) to stmt.getText(1))
        }
    }

    for (type in listOf("view", "trigger", "table")) {
        for ((objectType, name) in objects) {
            if (objectType != type) continue
            val keyword = when (type) {
                "view" -> "VIEW"
                "trigger" -> "TRIGGER"
                else -> "TABLE"
            }
            conn.execSQL("DROP $keyword IF EXISTS ${quoteIdentifier(name)};")
        }
    }
}

private fun StringBuilder.appendSqlStatement(sql: String) {
    append(sql.trimEnd(' ', '\n', '\r', '\t', ';'))
    append(";\n")
}

private suspend fun dumpTable(conn: SQLiteConnection, tableName: String, out: StringBuilder) {
    val table = quoteIdentifier(tableName)
    conn.prepare("SELECT * FROM $table;").use { stmt ->
        val columnCount = stmt.getColumnCount()
        val columns = (0 until columnCount).joinToString(", ") {
            quoteIdentifier(stmt.getColumnName(it))
        }
        val prefix = "INSERT INTO $table ($columns) VALUES ("

        while (stmt.step()) {
            out.append(prefix)
            for (i in 0 until columnCount) {
                if (i > 0) out.append(", ")
                appendSqlValue(stmt, i, out)
            }
            out.append(");\n")
        }
    }
}

private fun appendSqlValue(stmt: SQLiteStatement, index: Int, out: StringBuilder) {
    when (stmt.getColumnType(index)) {
        SQLITE_DATA_NULL -> out.append("NULL")
        SQLITE_DATA_INTEGER -> out.append(stmt.getLong(index))
        SQLITE_DATA_FLOAT -> out.append(sqlFloat(stmt.getDouble(index)))
        SQLITE_DATA_TEXT -> appendSqlText(stmt.getText(index), out)
        SQLITE_DATA_BLOB -> appendSqlBlob(stmt.getBlob(index), out)
        else -> out.append("NULL")
    }
}

private fun sqlFloat(value: Double): String = when {
    value.isNaN() -> "NULL"
    value == Double.POSITIVE_INFINITY -> "9e999"
    value == Double.NEGATIVE_INFINITY -> "-9e999"
    else -> value.toString()
}

private fun appendSqlText(value: String, out: StringBuilder) {
    // SQLite string literals cannot carry an embedded NUL, so such values are
    // written as bytes cast to TEXT instead.
    if (value.indexOf('\u0000') >= 0) {
        out.append("CAST(")
        appendSqlBlob(value.encodeToByteArray(), out)
        out.append(" AS TEXT)")
        return
    }

    out.append('\'')
    for (c in value) {
        if (c == '\'') out.append("''") else out.append(c)
    }
    out.append('\'')
}

private fun appendSqlBlob(bytes: ByteArray, out: StringBuilder) {
    out.append("X'")
    for (byte in bytes) {
        val value = byte.toInt() and 0xFF
        out.append(HEX[value ushr 4]).append(HEX[value and 0x0F])
    }
    out.append('\'')
}

private fun quoteIdentifier(name: String): String =
    "\"" + name.replace("\"", "\"\"") + "\""

private const val HEX = "0123456789abcdef"
