@file:OptIn(ExperimentalTestApi::class)

package org.vestifeed.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlin.test.Test
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import org.vestifeed.db.Database
import org.vestifeed.db.table.ConfTable
import org.vestifeed.db.table.EntryTable
import org.vestifeed.db.table.FeedTable
import org.vestifeed.ui.test.runVestiUiTest
import org.vestifeed.ui.test.saveScreenshotIfEnabled

/**
 * Representative desktop-window flows driven through the real [VestiApp]
 * composable: open the app on a seeded database, open an entry, go back, search
 * and open a result. Everything runs in an 800x600 headless Skia scene with the
 * desktop platform flags, so it covers the same tree and input path as the
 * window without touching a display server.
 */
class AppFlowTest {

    private class FakeDesktopPlatform : VestiPlatform {
        override val supportsPullToRefresh: Boolean = false
        override val supportsHardwareKeyboard: Boolean = true
        override fun openUrl(url: String, useBuiltInBrowser: Boolean) = Unit
        override fun shareText(text: String) = Unit
        override suspend fun cacheAudio(url: String, onProgress: (Double?) -> Unit): String? = null
        override fun playAudio(uri: String, title: String, subtitle: String) = Unit
        override fun stopAudio() = Unit
        override fun audioPositionMs(): Long? = null
        override fun audioDurationMs(): Long? = null
        override fun seekAudio(positionMs: Long) = Unit
    }

    private suspend fun seededDatabase(entriesView: ConfTable.EntriesView): Database {
        val db = Database(BundledSQLiteDriver(), ":memory:")
        db.connect()
        db.conf.insert(
            ConfTable.defaultConf().copy(
                backend = ConfTable.Backend.Embedded,
                syncOnStartup = false,
                entriesView = entriesView,
            ),
        )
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
        return db
    }

    @Test
    fun openEntryGoBackSearchAndOpenResult() = runVestiUiTest {
        val db = seededDatabase(ConfTable.EntriesView.List)
        try {
            setContent { VestiApp(FakeDesktopPlatform(), db, "test") }

            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(TestTags.ENTRY_LIST).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag(TestTags.entry("entry")).assertIsDisplayed().performClick()

            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(TestTags.ENTRY_TITLE).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag(TestTags.ENTRY_TITLE).assertTextEquals("Kotlin news")
            onNodeWithTag(TestTags.ENTRY_READER).assertIsDisplayed()
            saveScreenshotIfEnabled("app-entry-reader")

            onNodeWithTag(TestTags.BACK_BUTTON).performClick()
            // Opening the entry marked it read, so the Unread list is now empty
            // and draws its placeholder rather than the list container. Wait for
            // the entries screen itself instead.
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(TestTags.ENTRIES_SCREEN).fetchSemanticsNodes().isNotEmpty()
            }

            onNodeWithTag(TestTags.SEARCH_BUTTON).performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(TestTags.SEARCH_FIELD).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag(TestTags.SEARCH_FIELD).performTextInput("Kotlin")
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(TestTags.searchResult("entry")).fetchSemanticsNodes().isNotEmpty()
            }
            saveScreenshotIfEnabled("app-search-results")

            onNodeWithTag(TestTags.searchResult("entry")).performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(TestTags.ENTRY_TITLE).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag(TestTags.ENTRY_TITLE).assertTextEquals("Kotlin news")
        } finally {
            db.close()
        }
    }

    /**
     * The card grid at a fractional Wayland density: compact 291dp-wide layout
     * from an 800px window, which is what a 2.75x scaled Plasma session gives
     * the desktop host. Guards against density/layout regressions without
     * starting KWin or XWayland.
     */
    @Test
    fun cardsAtFractionalDesktopDensity() = runVestiUiTest(density = Density(2.75f)) {
        val db = seededDatabase(ConfTable.EntriesView.Cards)
        try {
            setContent { VestiApp(FakeDesktopPlatform(), db, "test") }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(TestTags.entry("entry")).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag(TestTags.entry("entry")).assertIsDisplayed()
            saveScreenshotIfEnabled("app-entries-2.75x")
        } finally {
            db.close()
        }
    }
}
