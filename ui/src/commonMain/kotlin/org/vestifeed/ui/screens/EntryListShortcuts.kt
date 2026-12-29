package org.vestifeed.ui.screens

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

/** A set of keyboard shortcuts handled above the app bar. */
internal fun interface KeyShortcutHandler {
    fun handle(event: KeyEvent): Boolean
}

/**
 * The topmost-entry actions the entry lists offer to the app-wide key handler.
 *
 * [EntriesScreen] fills these in while it is composed and clears them when it
 * leaves, so the shortcuts can never act on a list that is no longer displayed.
 * The handler itself lives above the app bar: after a click on the sync button
 * focus sits in the app bar, outside the list, and a list-local key handler
 * would stop receiving keys.
 */
internal class EntryListShortcuts : KeyShortcutHandler {
    var markTopRead: (() -> Unit)? = null
    var toggleTopBookmark: (() -> Unit)? = null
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
            Key.Spacebar -> markTopRead
            Key.S, Key.B -> toggleTopBookmark
            Key.PageUp -> pageUp
            Key.PageDown -> pageDown
            else -> null
        } ?: return false
        action()
        return true
    }

    /** Drops the actions because the entries screen behind them is gone. */
    fun clear() {
        markTopRead = null
        toggleTopBookmark = null
        pageUp = null
        pageDown = null
    }
}
