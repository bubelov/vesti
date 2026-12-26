package org.vestifeed.ui.screens

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EntryReaderShortcutsTest {

    private var up = 0
    private var down = 0
    private var pageUps = 0
    private var pageDowns = 0

    private val shortcuts = EntryReaderShortcuts().apply {
        scrollUp = { up++ }
        scrollDown = { down++ }
        pageUp = { pageUps++ }
        pageDown = { pageDowns++ }
    }

    private fun press(key: Key) = shortcuts.handleKey(key, KeyEventType.KeyDown)

    @Test
    fun upArrowScrollsUp() {
        assertTrue(press(Key.DirectionUp))
        assertEquals(1, up)
        assertEquals(0, down)
    }

    @Test
    fun downArrowScrollsDown() {
        assertTrue(press(Key.DirectionDown))
        assertEquals(0, up)
        assertEquals(1, down)
    }

    @Test
    fun pageUpScrollsUpAPage() {
        assertTrue(press(Key.PageUp))
        assertEquals(1, pageUps)
        assertEquals(0, pageDowns)
    }

    @Test
    fun pageDownScrollsDownAPage() {
        assertTrue(press(Key.PageDown))
        assertEquals(0, pageUps)
        assertEquals(1, pageDowns)
    }

    @Test
    fun scrollKeysAreLeftAloneWithoutActions() {
        shortcuts.clear()

        listOf(Key.DirectionUp, Key.DirectionDown, Key.PageUp, Key.PageDown)
            .forEach { assertFalse(press(it)) }
        assertEquals(0, up)
        assertEquals(0, down)
        assertEquals(0, pageUps)
        assertEquals(0, pageDowns)
    }

    @Test
    fun keyUpIsLeftAlone() {
        assertFalse(shortcuts.handleKey(Key.DirectionDown, KeyEventType.KeyUp))
        assertFalse(shortcuts.handleKey(Key.PageDown, KeyEventType.KeyUp))
        assertEquals(0, down)
        assertEquals(0, pageDowns)
    }

    @Test
    fun otherKeysAreLeftAlone() {
        assertFalse(press(Key.Enter))
        assertEquals(0, up)
        assertEquals(0, down)
        assertEquals(0, pageUps)
        assertEquals(0, pageDowns)
    }

    @Test
    fun clearingDropsAllActions() {
        shortcuts.clear()

        listOf(Key.DirectionUp, Key.DirectionDown, Key.PageUp, Key.PageDown)
            .forEach { assertFalse(press(it)) }
        assertEquals(0, up)
        assertEquals(0, down)
        assertEquals(0, pageUps)
        assertEquals(0, pageDowns)
    }
}
