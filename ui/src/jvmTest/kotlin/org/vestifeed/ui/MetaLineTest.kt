package org.vestifeed.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class MetaLineTest {

    @Test
    fun joinsThePartsWithDots() {
        assertEquals(
            "Feed · Jane Doe · 12 Nov 2026",
            metaLine("Feed", "Jane Doe", "12 Nov 2026"),
        )
    }

    /**
     * A personal blog publishes its entries with the blog's own name as the
     * author, and "Igor Bubelov · Igor Bubelov" reads like a bug.
     */
    @Test
    fun dropsAnAuthorThatRepeatsTheFeedTitle() {
        assertEquals(
            "Igor Bubelov · 28 Nov 2026",
            metaLine("Igor Bubelov", "Igor Bubelov", "28 Nov 2026"),
        )
    }

    @Test
    fun comparisonIgnoresCaseAndSurroundingSpace() {
        assertEquals(
            "Igor Bubelov · 28 Nov 2026",
            metaLine("Igor Bubelov ", " igor bubelov", "28 Nov 2026"),
        )
    }

    @Test
    fun skipsBlankParts() {
        assertEquals("Feed · 12 Nov 2026", metaLine("Feed", "", "   ", "12 Nov 2026"))
    }
}
