package org.vestifeed.ui

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The app-bar search action belongs to the aggregate entry tabs only. */
class GlobalSearchVisibilityTest {

    @Test
    fun unreadAndSavedOfferSearch() {
        assertTrue(Screen.Entries(EntriesList.Unread).showsGlobalSearch())
        assertTrue(Screen.Entries(EntriesList.Bookmarked).showsGlobalSearch())
    }

    @Test
    fun feedAndTagEntryListsDoNot() {
        assertFalse(Screen.Entries(EntriesList.BelongToFeed("feed")).showsGlobalSearch())
        assertFalse(Screen.Entries(EntriesList.BelongToTag("tag")).showsGlobalSearch())
    }

    @Test
    fun otherScreensDoNot() {
        val screens = listOf(
            Screen.EntryDetail("entry"),
            Screen.Feeds,
            Screen.CuratedFeeds,
            Screen.CuratedCollection("collection"),
            Screen.FeedSettings("feed"),
            Screen.Tags,
            Screen.Podcasts,
            Screen.Settings,
            Screen.DbStats,
        )

        screens.forEach { assertFalse(it.showsGlobalSearch(), "$it") }
    }
}
