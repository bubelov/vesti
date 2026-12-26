package org.vestifeed.ui.screens

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

/**
 * The scrolling actions the entry reader offers to the app-wide key handler.
 *
 * [EntryScreen] fills these in while its content is displayed and clears them
 * when it leaves, so the arrow keys cannot act on a reader that is gone. The
 * handler lives above the app bar so arrows keep working after focus lands on
 * one of the reader's app-bar buttons.
 */
internal class EntryReaderShortcuts : KeyShortcutHandler {
    var scrollUp: (() -> Unit)? = null
    var scrollDown: (() -> Unit)? = null
    var pageUp: (() -> Unit)? = null
    var pageDown: (() -> Unit)? = null

    override fun handle(event: KeyEvent): Boolean = handleKey(event.key, event.type)

    /**
     * Runs the action bound to [key] on [type], returning whether the key was
     * consumed. Only the key-down event acts; the matching key-up passes
     * through.
     */
    fun handleKey(key: Key, type: KeyEventType): Boolean {
        if (type != KeyEventType.KeyDown) return false
        val action = when (key) {
            Key.DirectionUp -> scrollUp
            Key.DirectionDown -> scrollDown
            Key.PageUp -> pageUp
            Key.PageDown -> pageDown
            else -> null
        } ?: return false
        action()
        return true
    }

    /** Drops the actions because the reader screen behind them is gone. */
    fun clear() {
        scrollUp = null
        scrollDown = null
        pageUp = null
        pageDown = null
    }
}
