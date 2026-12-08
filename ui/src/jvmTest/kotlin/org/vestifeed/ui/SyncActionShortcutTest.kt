package org.vestifeed.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.vestifeed.ui.screens.EntryListShortcuts

/**
 * The app bar's sync action must not take the entry shortcuts down with it.
 *
 * Clicking Update focuses the button; if the button then disables itself while
 * the run is under way, focus leaves [EntryShortcutHost] and Space/S/B stop
 * reaching the list — the newest entries cannot be marked read any more.
 */
class SyncActionShortcutTest {

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun spaceStillActsAfterTheSyncButtonStartsARun() = runComposeUiTest {
        var read = 0
        var clicks = 0
        var running by mutableStateOf(false)
        lateinit var buttonFocus: FocusRequester

        setContent {
            val shortcuts = remember {
                EntryListShortcuts().apply { markTopRead = { read++ } }
            }
            buttonFocus = remember { FocusRequester() }
            EntryShortcutHost(
                active = true,
                focusKey = "unread",
                shortcuts = shortcuts,
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(Modifier.fillMaxSize()) {
                    SyncAction(
                        running = running,
                        onClick = {
                            clicks++
                            running = true
                        },
                        modifier = Modifier
                            .focusRequester(buttonFocus)
                            .testTag("sync"),
                    )
                }
            }
        }

        runOnIdle { buttonFocus.requestFocus() }

        // The reader presses Update; the sync starts and the button turns into
        // a spinner, staying focused.
        onNodeWithTag("sync").performClick()
        runOnIdle {
            assertTrue(running)
            assertEquals(1, clicks)
        }
        waitForIdle()

        // Space still reaches the list instead of being swallowed.
        onNodeWithTag("sync").performKeyInput { pressKey(Key.Spacebar) }
        runOnIdle { assertEquals(1, read) }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun clicksWhileARunIsUnderWayAreIgnored() = runComposeUiTest {
        var clicks = 0
        val running = true

        setContent {
            SyncAction(
                running = running,
                onClick = { clicks++ },
                modifier = Modifier.testTag("sync"),
            )
        }

        onNodeWithTag("sync").performClick()
        runOnIdle { assertEquals(0, clicks) }
    }
}
