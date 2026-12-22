package org.vestifeed.util

import kotlin.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InstantExtTest {

    @Test
    fun malformedRfc822OffsetsReturnNullInsteadOfThrowing() {
        assertNull("Sun, 02 Aug 2026 13:16:00 +2500".toInstantOrNull())
        assertNull("Sun, 02 Aug 2026 13:16:00 +05:99".toInstantOrNull())
    }

    @Test
    fun parsesRfc822OffsetsAndNamedZones() {
        assertEquals(
            Instant.parse("2026-08-02T13:16:00Z"),
            "Sun, 02 Aug 2026 13:16:00 GMT".toInstantOrNull(),
        )
        assertEquals(
            Instant.parse("2026-08-02T08:16:00Z"),
            "Sun, 02 Aug 2026 13:16:00 +0500".toInstantOrNull(),
        )
    }

    @Test
    fun parsesNaiveDateTimeWithAnOffset() {
        assertEquals(
            Instant.parse("2026-07-09T06:19:01Z"),
            "2026-07-09 11:19:01+05:00".toInstantOrNull(),
        )
        assertNull("2026-07-09 11:19:01+25:00".toInstantOrNull())
    }

    @Test
    fun dbStringKeepsChronologicalTextOrderWithinASecond() {
        val whole = Instant.parse("2026-08-02T13:16:00Z")
        val fractional = Instant.parse("2026-08-02T13:16:00.123Z")

        assertEquals("2026-08-02T13:16:00.000000000Z", whole.toDbString())
        assertEquals("2026-08-02T13:16:00.123000000Z", fractional.toDbString())
        assert(whole.toDbString() < fractional.toDbString())
        assert(fractional.toDbString() < "2026-08-02T13:16:01.000000000Z")
    }
}
