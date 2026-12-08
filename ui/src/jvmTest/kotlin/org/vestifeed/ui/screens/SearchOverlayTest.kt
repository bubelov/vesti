package org.vestifeed.ui.screens

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import org.vestifeed.db.Database
import org.vestifeed.db.table.EntryTable
import org.vestifeed.db.table.FeedTable
import org.vestifeed.ui.AppState
import org.vestifeed.ui.resources.Res
import org.vestifeed.ui.resources.type_at_least_3_characters_to_search
import org.vestifeed.ui.VestiPlatform

/**
 * The full-screen search view: typing runs a debounced query, and opening a
 * result reports the entry and asks the view to close.
 */
class SearchOverlayTest {

    private class FakePlatform : VestiPlatform {
        override fun openUrl(url: String, useBuiltInBrowser: Boolean) = Unit
        override fun shareText(text: String) = Unit
        override suspend fun cacheAudio(url: String, onProgress: (Double?) -> Unit): String? = null
        override fun playAudio(uri: String, title: String, subtitle: String) = Unit
        override fun stopAudio() = Unit
        override fun audioPositionMs(): Long? = null
        override fun audioDurationMs(): Long? = null
        override fun seekAudio(positionMs: Long) = Unit
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun typingFindsAnEntryAndOpeningItClosesTheSearch() = runComposeUiTest {
        val db = Database(BundledSQLiteDriver(), ":memory:")
        runBlocking {
            db.connect()
            db.feed.insertOrReplace(FeedTable.Feed("feed", "Example feed", null, null))
            db.entry.insertOrReplace(
                listOf(
                    EntryTable.Entry(
                        contentType = null,
                        contentSrc = null,
                        contentText = "An article about Kotlin coroutines.",
                        summary = "Kotlin coroutines explained.",
                        id = "entry",
                        feedId = "feed",
                        title = "Kotlin news",
                        published = Instant.parse("2026-12-01T10:00:00Z"),
                        updated = Instant.parse("2026-12-01T10:00:00Z"),
                        authorName = "",
                        extRead = false,
                        extReadSynced = false,
                        extBookmarked = false,
                        extBookmarkedSynced = false,
                        extCommentsUrl = "",
                        extOpenGraphImageChecked = false,
                        extOpenGraphImageUrl = "",
                        extOpenGraphImageFetchedAt = null,
                        extOpenGraphImageLog = "",
                    ),
                ),
            )
        }
        val appScope = CoroutineScope(Dispatchers.Default)
        val state = AppState(FakePlatform(), db, appScope, "test")
        var opened: String? = null
        var dismissed = false

        setContent {
            SearchOverlay(
                state = state,
                onDismiss = { dismissed = true },
                onOpenEntry = { opened = it },
            )
        }

        // The M3 view opens focused on its field and asks for a longer query.
        waitForIdle()
        val hint = runBlocking { getString(Res.string.type_at_least_3_characters_to_search) }
        onNodeWithText(hint).assertIsDisplayed()
        onNode(hasSetTextAction()).assertIsFocused().performTextInput("Kotlin")

        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("Kotlin news").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("Kotlin news").performClick()

        runOnIdle { assertEquals("entry", opened) }
        waitUntil(timeoutMillis = 5_000) { dismissed }

        appScope.cancel()
        db.close()
    }
}
