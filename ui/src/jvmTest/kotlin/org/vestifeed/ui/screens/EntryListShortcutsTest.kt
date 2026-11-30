package org.vestifeed.ui.screens

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EntryListShortcutsTest {

    private var read = 0
    private var bookmarked = 0

    private val shortcuts = EntryListShortcuts().apply {
        markTopRead = { read++ }
        toggleTopBookmark = { bookmarked++ }
    }

    private fun press(key: Key) = shortcuts.handleKey(key, KeyEventType.KeyDown)

    @Test
    fun spaceMarksTheTopEntryRead() {
        assertTrue(press(Key.Spacebar))
        assertEquals(1, read)
        assertEquals(0, bookmarked)
    }

    @Test
    fun sSavesTheTopEntry() {
        assertTrue(press(Key.S))
        assertEquals(0, read)
        assertEquals(1, bookmarked)
    }

    @Test
    fun bSavesTheTopEntry() {
        assertTrue(press(Key.B))
        assertEquals(0, read)
        assertEquals(1, bookmarked)
    }

    @Test
    fun spaceIsLeftAloneWithoutAReadAction() {
        shortcuts.markTopRead = null

        assertFalse(press(Key.Spacebar))
        assertEquals(0, read)
        assertEquals(0, bookmarked)
    }

    @Test
    fun bookmarkKeysAreLeftAloneWithoutABookmarkAction() {
        shortcuts.toggleTopBookmark = null

        assertFalse(press(Key.S))
        assertFalse(press(Key.B))
        assertEquals(0, read)
        assertEquals(0, bookmarked)
    }

    @Test
    fun keyUpIsLeftAlone() {
        assertFalse(shortcuts.handleKey(Key.Spacebar, KeyEventType.KeyUp))
        assertEquals(0, read)
    }

    @Test
    fun otherKeysAreLeftAlone() {
        assertFalse(press(Key.Enter))
        assertEquals(0, read)
        assertEquals(0, bookmarked)
    }

    @Test
    fun clearingDropsBothActions() {
        shortcuts.clear()

        listOf(Key.Spacebar, Key.S, Key.B).forEach { assertFalse(press(it)) }
        assertEquals(0, read)
        assertEquals(0, bookmarked)
    }
}
