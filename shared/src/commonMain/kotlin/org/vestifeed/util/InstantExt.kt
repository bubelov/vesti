package org.vestifeed.util

import kotlin.time.Instant
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.Month
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.toInstant

/**
 * Parses [this] as an instant, throwing when it is malformed.
 *
 * Feed timestamps arrive in one of three shapes, all handled here:
 * - ISO-8601 with an offset (`2026-03-10T12:04:09Z`, `…+05:00`)
 * - ISO-8601 without a zone (`2026-07-09 11:19:01`), assumed UTC
 * - RFC 822, the RSS 2.0 standard (`Sun, 02 Aug 2026 13:16:00 +0000`)
 */
fun String.toInstant(): Instant =
    toInstantOrNull() ?: throw IllegalArgumentException("Unparseable instant: $this")

fun String.toInstantOrNull(): Instant? {
    val raw = trim()
    if (raw.isEmpty()) return null

    runCatching { Instant.parse(raw) }.getOrNull()?.let { return it }

    NAIVE_DATE_TIME.matchEntire(raw)?.let { match ->
        val (year, month, day, hour, minute, second, fraction, zone) = match.destructured
        val nanosecond = fraction.take(9).padEnd(9, '0').toIntOrNull() ?: 0
        val offset = if (zone.isEmpty()) {
            UtcOffset.ZERO
        } else {
            runCatching { parseOffset(zone) }.getOrNull() ?: return null
        }
        return runCatching {
            LocalDateTime(
                year = year.toInt(),
                month = Month(month.toInt()),
                day = day.toInt(),
                hour = hour.toInt(),
                minute = minute.toInt(),
                second = second.toInt(),
                nanosecond = nanosecond,
            ).toInstant(offset)
        }.getOrNull()
    }

    return parseRfc822(raw)
}

/**
 * How many fractional digits [toDbString] writes.
 */
private const val DB_FRACTION_DIGITS = 9

/**
 * Formats [this] as the fixed-width ISO-8601 UTC text the `TEXT` timestamp
 * columns are stored in and sorted by ([toInstantOrNull] parses it back).
 *
 * [Instant.toString] omits the fractional part when the nanosecond field is
 * zero and otherwise emits 3, 6 or 9 digits, so instants within one second can
 * be written with different widths. The schema compares and orders those
 * columns as text (see `EntryTable.UNREAD_LIST_INDEX`), where a shorter form
 * sorts after a wider one — `…:09.123Z` < `…:09Z`, because `'.' < 'Z'` — which
 * is the opposite of the instants' real order. Padding every value to nine
 * digits makes text order equal time order.
 */
fun Instant.toDbString(): String {
    val iso = toString()
    // An Instant has no offset: `toString` always ends with 'Z'.
    val secondsEnd = iso.length - 1
    val dot = iso.indexOf('.')
    val seconds = if (dot < 0) iso.substring(0, secondsEnd) else iso.substring(0, dot)
    val fraction = if (dot < 0) "" else iso.substring(dot + 1, secondsEnd)

    return buildString(seconds.length + DB_FRACTION_DIGITS + 2) {
        append(seconds)
        append('.')
        append(fraction)
        repeat(DB_FRACTION_DIGITS - fraction.length) { append('0') }
        append('Z')
    }
}

private val NAIVE_DATE_TIME = Regex(
    """^(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2}):(\d{2})(?:\.(\d+))?(Z|[+-]\d{2}:?\d{2})?$""",
    RegexOption.IGNORE_CASE,
)

private val RFC822 = Regex(
    """^(?:[A-Za-z]{3},\s*)?(\d{1,2})\s+([A-Za-z]{3})\s+(\d{2,4})\s+(\d{2}):(\d{2})(?::(\d{2}))?\s*([+-]\d{4}|[+-]\d{2}:\d{2}|Z|UT|UTC|GMT|EST|EDT|CST|CDT|MST|MDT|PST|PDT)?$""",
    RegexOption.IGNORE_CASE,
)

private val MONTHS = mapOf(
    "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "may" to 5, "jun" to 6,
    "jul" to 7, "aug" to 8, "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12,
)

private fun parseRfc822(raw: String): Instant? {
    val match = RFC822.matchEntire(raw) ?: return null
    val (dayRaw, monthRaw, yearRaw, hourRaw, minuteRaw, secondRaw, zoneRaw) = match.destructured

    val month = MONTHS[monthRaw.lowercase()] ?: return null
    val day = dayRaw.toIntOrNull() ?: return null
    val year = (yearRaw.toIntOrNull() ?: return null).let {
        if (it < 100) (if (it >= 70) 1900 + it else 2000 + it) else it
    }
    val hour = hourRaw.toIntOrNull() ?: return null
    val minute = minuteRaw.toIntOrNull() ?: return null
    val second = secondRaw.toIntOrNull() ?: 0
    val offset = if (zoneRaw.isEmpty()) {
        UtcOffset.ZERO
    } else {
        runCatching { parseOffset(zoneRaw) }.getOrNull() ?: return null
    }

    return runCatching {
        LocalDateTime(year, Month(month), day, hour, minute, second).toInstant(offset)
    }.getOrNull()
}

private fun parseOffset(raw: String): UtcOffset? {
    if (raw.isEmpty()) return null
    if (raw.equals("Z", true) || raw.equals("UT", true) || raw.equals("UTC", true) ||
        raw.equals("GMT", true)
    ) {
        return UtcOffset.ZERO
    }
    when (raw.uppercase()) {
        "EST" -> return UtcOffset(-5, 0)
        "EDT" -> return UtcOffset(-4, 0)
        "CST" -> return UtcOffset(-6, 0)
        "CDT" -> return UtcOffset(-5, 0)
        "MST" -> return UtcOffset(-7, 0)
        "MDT" -> return UtcOffset(-6, 0)
        "PST" -> return UtcOffset(-8, 0)
        "PDT" -> return UtcOffset(-7, 0)
    }

    val negative = raw.startsWith("-")
    val digits = raw.removePrefix("+").removePrefix("-").replace(":", "")
    val hours = digits.take(2).toIntOrNull() ?: return null
    val minutes = digits.drop(2).take(2).toIntOrNull() ?: 0
    val sign = if (negative) -1 else 1
    return UtcOffset(sign * hours, sign * minutes)
}
