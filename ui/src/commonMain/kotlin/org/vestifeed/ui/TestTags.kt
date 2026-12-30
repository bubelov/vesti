package org.vestifeed.ui

/**
 * Stable handles for Compose UI tests (`runVestiUiTest` / `runComposeUiTest`).
 *
 * Keep these in one place so tests never have to select nodes by localized UI
 * strings: a translation change or a redesign then cannot break the tests that
 * only care about behaviour. Add a tag here first, then attach it with
 * `Modifier.testTag(...)` to the semantics node the test should act on.
 */
object TestTags {
    /** The whole scaffold, present on every screen after sign-in. */
    const val APP_ROOT = "vesti.app"
    const val MAIN_SCAFFOLD = "vesti.scaffold"
    const val TOP_BAR = "vesti.topBar"
    const val BOTTOM_BAR = "vesti.bottomBar"

    /** App-bar actions. */
    const val BACK_BUTTON = "vesti.action.back"
    const val SYNC_BUTTON = "vesti.action.sync"
    const val SEARCH_BUTTON = "vesti.action.search"
    const val ENTRY_FIND_BUTTON = "vesti.action.entryFind"
    const val BOOKMARK_BUTTON = "vesti.action.bookmark"
    const val ADD_FEED_BUTTON = "vesti.action.addFeed"

    /** Bottom navigation tabs. */
    fun navTab(id: String): String = "vesti.nav.$id"

    /** Screens and their main containers. */
    const val ENTRIES_SCREEN = "vesti.screen.entries"
    const val ENTRY_LIST = "vesti.entries.list"
    const val ENTRY_READER = "vesti.screen.entry"
    const val ENTRY_TITLE = "vesti.entry.title"
    const val ENTRY_FIND_FIELD = "vesti.entry.findField"
    const val SEARCH_OVERLAY = "vesti.screen.search"
    const val SEARCH_FIELD = "vesti.search.field"
    const val SEARCH_RESULTS = "vesti.search.results"
    const val FEEDS_SCREEN = "vesti.screen.feeds"
    const val FEED_LIST = "vesti.feeds.list"
    const val SETTINGS_SCREEN = "vesti.screen.settings"

    /** A row in the active entries list / a result in global search. */
    fun entry(entryId: String): String = "vesti.entry.$entryId"
    fun searchResult(entryId: String): String = "vesti.search.result.$entryId"
}
