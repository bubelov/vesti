package org.vestifeed.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.vestifeed.ui.screens.EntryListShortcuts

class EntryShortcutHostTest {

    /**
     * A click on the app-bar sync action leaves focus on that button, and a
     * focused `clickable` consumes Space itself. The shortcut has to win from
     * above the app bar, or every key would stop working until the list is
     * clicked again.
     */
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun spaceStillActsWhenAFocusedButtonOwnsTheFocus() = runComposeUiTest {
        var read = 0
        var clicks = 0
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
                    Button(
                        onClick = { clicks++ },
                        modifier = Modifier
                            .focusRequester(buttonFocus)
                            .testTag("sync"),
                    ) {
                        Text("Sync")
                    }
                }
            }
        }

        // Reproduce the state left by clicking the app bar's sync action.
        runOnIdle { buttonFocus.requestFocus() }

        onNodeWithTag("sync").performKeyInput { pressKey(Key.Spacebar) }

        runOnIdle {
            assertEquals(1, read)
            assertEquals(0, clicks)
        }
    }
}
