package org.vestifeed.db

import androidx.sqlite.SQLiteStatement

fun SQLiteStatement.bindTextOrNull(index: Int, value: String?) {
    if (value == null) bindNull(index) else bindText(index, value)
}

/**
 * How many values to bind into one `IN (...)` list. Comfortably below SQLite's
 * usual 999 bound-variable limit, so a caller cannot accidentally exceed it by
 * passing a large set of feed ids.
 */
internal const val SQL_VARIABLE_CHUNK_SIZE = 500

fun SQLiteStatement.bindBooleanOrNull(index: Int, value: Boolean?) {
    if (value == null) bindNull(index) else bindInt(index, if (value) 1 else 0)
}

/**
 * Binds [value] as a number, which is what a `REAL` column holds. Passing the
 * text form instead (`value.toString()`) only works while SQLite can convert
 * it losslessly, and a `STRICT` table rejects the values it cannot — `NaN` and
 * `Infinity` have no numeric spelling.
 */
fun SQLiteStatement.bindDoubleOrNull(index: Int, value: Double?) {
    if (value == null) bindNull(index) else bindDouble(index, value)
}

fun SQLiteStatement.getDoubleOrNull(index: Int): Double? =
    if (isNull(index)) null else getDouble(index)

fun SQLiteStatement.getTextOrNull(index: Int): String? =
    if (isNull(index)) null else getText(index)

fun SQLiteStatement.getBoolOrNull(index: Int): Boolean? =
    if (isNull(index)) null else getInt(index) != 0
