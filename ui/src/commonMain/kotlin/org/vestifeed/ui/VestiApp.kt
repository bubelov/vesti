@file:OptIn(ExperimentalMaterial3Api::class)

package org.vestifeed.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import kotlinx.coroutines.CancellationException
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.vestifeed.db.Database
import org.vestifeed.ui.i18n.ProvideAppLanguage
import org.vestifeed.ui.icons.MaterialSymbol
import org.vestifeed.ui.icons.MaterialSymbols
import org.vestifeed.ui.resources.Res
import org.vestifeed.ui.resources.add_feed
import org.vestifeed.ui.resources.app_name
import org.vestifeed.ui.resources.back
import org.vestifeed.ui.resources.bookmark
import org.vestifeed.ui.resources.browse_curated_feeds
import org.vestifeed.ui.resources.curated_feeds
import org.vestifeed.ui.resources.database_statistics
import org.vestifeed.ui.resources.diagnostics
import org.vestifeed.ui.resources.entry
import org.vestifeed.ui.resources.error
import org.vestifeed.ui.resources.export_opml
import org.vestifeed.ui.resources.feed
import org.vestifeed.ui.resources.feed_settings
import org.vestifeed.ui.resources.feeds
import org.vestifeed.ui.resources.fetch_full_post
import org.vestifeed.ui.resources.fetching_full_post
import org.vestifeed.ui.resources.import_opml
import org.vestifeed.ui.resources.mark_as_read
import org.vestifeed.ui.resources.mark_as_unread
import org.vestifeed.ui.resources.more_options
import org.vestifeed.ui.resources.open_in_browser
import org.vestifeed.ui.resources.podcasts
import org.vestifeed.ui.resources.prepare_report
import org.vestifeed.ui.resources.preparing_report
import org.vestifeed.ui.resources.remove_bookmark
import org.vestifeed.ui.resources.saved
import org.vestifeed.ui.resources.saved_n
import org.vestifeed.ui.resources.search
import org.vestifeed.ui.resources.search_entry
import org.vestifeed.ui.resources.settings
import org.vestifeed.ui.resources.share
import org.vestifeed.ui.resources.sync
import org.vestifeed.ui.resources.tag
import org.vestifeed.ui.resources.tag_feed_count
import org.vestifeed.ui.resources.tags
import org.vestifeed.ui.resources.unread
import org.vestifeed.ui.resources.unread_n
import org.vestifeed.sync.SyncReason
import org.vestifeed.ui.playback.PodcastNowPlayingBar
import org.vestifeed.ui.screens.AuthScreen
import org.vestifeed.ui.screens.CuratedCollectionScreen
import org.vestifeed.ui.screens.CuratedCollectionsScreen
import org.vestifeed.ui.screens.DbStatsScreen
import org.vestifeed.ui.screens.DiagnosticsScreen
import org.vestifeed.ui.screens.EntriesScreen
import org.vestifeed.ui.screens.EntryListShortcuts
import org.vestifeed.ui.screens.EntryReaderShortcuts
import org.vestifeed.ui.screens.EntryScreen
import org.vestifeed.ui.screens.FeedSettingsScreen
import org.vestifeed.ui.screens.FeedsScreen
import org.vestifeed.ui.screens.KeyShortcutHandler
import org.vestifeed.ui.screens.PodcastsScreen
import org.vestifeed.ui.screens.SearchOverlay
import org.vestifeed.ui.screens.SettingsScreen
import org.vestifeed.ui.screens.TagsScreen
import org.vestifeed.ui.screens.UpdateAvailableDialog
import org.vestifeed.ui.theme.VestiTheme
import org.vestifeed.ui.theme.vestiNavItemColors

/**
 * The shared root composable. Every host (Android, wasm, desktop) calls this
 * with its own [Database] and [VestiPlatform]. The database is connected lazily
 * on first composition.
 */
@Composable
fun VestiApp(
    platform: VestiPlatform,
    database: Database,
    userAgent: String,
    /**
     * Overrides the display density, used by the desktop host to apply the
     * Wayland session's fractional scale; see [VestiTheme].
     */
    density: Density? = null,
    /** Shared with a host background worker when the host has one. */
    sync: org.vestifeed.sync.Sync? = null,
) {
    val scope = rememberCoroutineScope()
    val state = remember {
        if (sync != null) AppState(platform, database, scope, userAgent, sync)
        else AppState(platform, database, scope, userAgent)
    }

    VestiImageLoader(userAgent, diskCacheDirectory = platform.imageCacheDirectory)
    var connectError by remember { mutableStateOf<Throwable?>(null) }
    LaunchedEffect(Unit) {
        try {
            state.connect()
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            // On the browser the database worker can refuse to open (for
            // example when another tab holds the single-tab OPFS pool). Show
            // the reason instead of leaving the loading spinner up forever.
            connectError = t
        }
    }

    // Wraps the whole tree so every stringResource() resolves against the
    // user's language choice (null = system default); see ProvideAppLanguage.
    ProvideAppLanguage(state.conf.language) {
        VestiTheme(density = density) {
            if (!state.connected) {
                Surface(Modifier.fillMaxSize()) {
                    Box(
                        Modifier.fillMaxSize().padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val failure = connectError
                        if (failure == null) {
                            CircularProgressIndicator()
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = stringResource(Res.string.error),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    text = failure.message ?: failure.toString(),
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                        }
                    }
                }
                return@VestiTheme
            }

            // The system/browser back gesture walks the app's own back stack, so
            // opening an entry and going back returns to the list instead of
            // closing the app. At the root (nothing to pop) it is left to the
            // platform, which exits as usual. Dialogs sit above this and still
            // consume back themselves.
            val backState = rememberNavigationEventState(NavigationEventInfo.None)
            NavigationBackHandler(
                state = backState,
                isBackEnabled = state.canGoBack(),
                onBackCompleted = { state.pop() },
            )

            when (val screen = state.screen) {
                Screen.Auth -> AuthScreen(state)
                Screen.Loading -> Unit
                else -> MainScaffold(state, screen)
            }

            UpdateAvailableDialog(state)
        }
    }
}

@Composable
private fun MainScaffold(state: AppState, screen: Screen) {
    // The entry-list and reader shortcuts are handled above the app bar. After
    // a click on the sync or bookmark button focus sits in the app bar, so a
    // key handler installed on the list or reader itself would never see the
    // keys again.
    val shortcuts = remember { EntryListShortcuts() }
    val readerShortcuts = remember { EntryReaderShortcuts() }
    // Search is an overlay rather than a destination: the M3 search view is
    // modal, and opening a result leaves the list (or feed) underneath it.
    var searchOpen by remember { mutableStateOf(false) }
    // While the search view or the reader's find bar is up its text field owns
    // the keyboard; the list or reader must not keep a preview handler that
    // could eat characters or arrow keys from the field.
    val listShortcutsActive = screen is Screen.Entries && !searchOpen
    val readerShortcutsActive = screen is Screen.EntryDetail && !state.entrySearchVisible
    EntryShortcutHost(
        active = listShortcutsActive || readerShortcutsActive,
        focusKey = screen,
        shortcuts = if (screen is Screen.EntryDetail) readerShortcuts else shortcuts,
        modifier = Modifier.fillMaxSize().testTag(TestTags.APP_ROOT),
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize().testTag(TestTags.MAIN_SCAFFOLD),
            topBar = { AppTopBar(state, screen, onSearch = { searchOpen = true }) },
            // The bar switches between the root tabs; a pushed screen (an entry, a
            // feed's settings) is a detour under the back arrow, and giving it the
            // bar's height buys nothing while it competes with the content. The
            // podcast player stays above either, so it survives navigation.
            bottomBar = {
                Column {
                    val pushed = state.canGoBack()
                    PodcastNowPlayingBar(state, padNavigationBars = pushed)
                    if (!pushed) BottomBar(state, screen)
                }
            },
            floatingActionButton = {
                // Following a new feed is the Feeds screen's primary action.
                if (screen is Screen.Feeds) {
                    FloatingActionButton(
                        onClick = { state.addFeedDialogVisible = true },
                        modifier = Modifier.testTag(TestTags.ADD_FEED_BUTTON),
                    ) {
                        MaterialSymbol(MaterialSymbols.Add, contentDescription = stringResource(Res.string.add_feed))
                    }
                }
            },
        ) { padding ->
            Box(Modifier.padding(padding).fillMaxSize()) {
                when (screen) {
                    is Screen.Entries -> EntriesScreen(state, screen, shortcuts)
                    is Screen.EntryDetail -> EntryScreen(state, screen.entryId, readerShortcuts)
                    Screen.Feeds -> FeedsScreen(state)
                    Screen.CuratedFeeds -> CuratedCollectionsScreen(state)
                    is Screen.CuratedCollection -> CuratedCollectionScreen(state, screen.collectionId)
                    is Screen.FeedSettings -> FeedSettingsScreen(state, screen.feedId)
                    Screen.Tags -> TagsScreen(state)
                    Screen.Podcasts -> PodcastsScreen(state)
                    Screen.Settings -> SettingsScreen(state)
                    Screen.DbStats -> DbStatsScreen(state)
                    Screen.Diagnostics -> DiagnosticsScreen(state)
                    else -> Unit
                }
            }
        }

        if (searchOpen) {
            SearchOverlay(
                state = state,
                onDismiss = { searchOpen = false },
                onOpenEntry = { entryId -> state.navigate(Screen.EntryDetail(entryId)) },
            )
        }
    }
}

/**
 * Hosts the scaffold and gives the entry lists a stable shortcut target.
 *
 * Focus is requested when the screen changes ([focusKey]), so the keys work on
 * arrival without a click. The handler previews keys: after a click on the sync
 * button focus rests on that button, and a focused `clickable` consumes Space
 * themselves, so only a preview from above the app bar keeps the shortcut alive.
 * Being focusable only while [active] leaves screens with text fields to their
 * own focus, and the list fills in the actual actions.
 */
@Composable
internal fun EntryShortcutHost(
    active: Boolean,
    focusKey: Any?,
    shortcuts: KeyShortcutHandler,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(active, focusKey) {
        if (active) focusRequester.requestFocus()
    }

    Box(
        modifier = modifier
            .then(
                if (active) Modifier.focusRequester(focusRequester).focusable() else Modifier,
            )
            .onPreviewKeyEvent { if (active) shortcuts.handle(it) else false },
        content = content,
    )
}

/**
 * Whether the current entry list draws the running sync's progress itself.
 *
 * On hosts with the pull gesture the list shows the pull-to-refresh indicator
 * for every run (the first-sync placeholder on an empty database carries its
 * own spinner as well), so the app bar must not draw a second one for the same
 * sync. [org.vestifeed.sync.Sync] still owns the state; this only decides who
 * renders it.
 */
internal fun entryListShowsSyncProgress(
    running: Boolean,
    onEntriesScreen: Boolean,
    supportsPullToRefresh: Boolean,
): Boolean = running && onEntriesScreen && supportsPullToRefresh

/**
 * Whether the app bar offers the global entry search.
 *
 * Only the two aggregate entry tabs — Unread and Saved — get it. A feed's or a
 * tag's own entry list is filtered already, and the other tabs (feeds, tags,
 * podcasts, settings) are not entry lists at all.
 */
internal fun Screen.showsGlobalSearch(): Boolean =
    this is Screen.Entries &&
        (list is EntriesList.Unread || list is EntriesList.Bookmarked)

@Composable
private fun AppTopBar(state: AppState, screen: Screen, onSearch: () -> Unit) {
    val running by state.sync.running.collectAsState()

    val curatedCollection = (screen as? Screen.CuratedCollection)
        ?.let { state.curatedCatalog?.collection(it.collectionId) }

    val title = when (screen) {
        is Screen.Entries -> when (val list = screen.list) {
            EntriesList.Unread -> stringResource(Res.string.unread_n, state.unreadCount)
            EntriesList.Bookmarked -> stringResource(Res.string.saved_n, state.bookmarkedCount)
            is EntriesList.BelongToFeed -> stringResource(Res.string.feed)
            is EntriesList.BelongToTag -> stringResource(Res.string.tag)
        }
        is Screen.EntryDetail -> state.entryFeedTitle.ifBlank { stringResource(Res.string.entry) }
        Screen.Feeds -> stringResource(Res.string.feeds)
        Screen.CuratedFeeds -> stringResource(Res.string.curated_feeds)
        is Screen.CuratedCollection -> curatedCollection?.name
            ?: stringResource(Res.string.curated_feeds)
        is Screen.FeedSettings -> stringResource(Res.string.feed_settings)
        Screen.Tags -> stringResource(Res.string.tags)
        Screen.Podcasts -> stringResource(Res.string.podcasts)
        Screen.Settings -> stringResource(Res.string.settings)
        Screen.DbStats -> stringResource(Res.string.database_statistics)
        Screen.Diagnostics -> stringResource(Res.string.diagnostics)
        else -> stringResource(Res.string.app_name)
    }

    val subtitle = curatedCollection?.let { collection ->
        pluralStringResource(Res.plurals.tag_feed_count, collection.feeds.size, collection.feeds.size)
    }

    TopAppBar(
        modifier = Modifier.testTag(TestTags.TOP_BAR),
        title = {
            Column {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                subtitle?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        navigationIcon = {
            if (state.canGoBack()) {
                IconButton(
                    onClick = { state.pop() },
                    modifier = Modifier.testTag(TestTags.BACK_BUTTON),
                ) {
                    MaterialSymbol(
                        MaterialSymbols.ArrowBack,
                        contentDescription = stringResource(Res.string.back),
                    )
                }
            }
        },
        actions = {
            // Syncing only makes sense on the entry lists, and the stats screen
            // offers it so the sync card can be refreshed where it is read.
            // While an entry list draws the run's progress itself (its
            // pull-to-refresh indicator), the action is hidden rather than
            // replaced by a second spinner.
            val progressOnScreen = entryListShowsSyncProgress(
                running = running,
                onEntriesScreen = screen is Screen.Entries,
                supportsPullToRefresh = state.platform.supportsPullToRefresh,
            )
            if ((screen is Screen.Entries || screen is Screen.DbStats) && !progressOnScreen) {
                SyncAction(
                    running = running,
                    onClick = {
                        state.sync.clearError()
                        state.sync.runInBackground(SyncReason.User)
                    },
                )
            }
            if (screen is Screen.EntryDetail) {
                IconButton(
                    onClick = { state.toggleEntryBookmark(screen.entryId) },
                    modifier = Modifier.testTag(TestTags.BOOKMARK_BUTTON),
                ) {
                    MaterialSymbol(
                        glyph = MaterialSymbols.Bookmark,
                        filled = state.entryBookmarked,
                        contentDescription = if (state.entryBookmarked) {
                            stringResource(Res.string.remove_bookmark)
                        } else {
                            stringResource(Res.string.bookmark)
                        },
                    )
                }
            }
            if (screen is Screen.EntryDetail) {
                // On the reader, search finds within the entry text, not the
                // global entry list. Once the find bar is open it carries its
                // own close button, so hide this one to avoid duplicating it.
                if (!state.entrySearchVisible) {
                    IconButton(
                        onClick = { state.entrySearchVisible = true },
                        modifier = Modifier.testTag(TestTags.ENTRY_FIND_BUTTON),
                    ) {
                        MaterialSymbol(
                            MaterialSymbols.Search,
                            contentDescription = stringResource(Res.string.search_entry),
                        )
                    }
                }
            } else if (screen.showsGlobalSearch()) {
                IconButton(
                    onClick = onSearch,
                    modifier = Modifier.testTag(TestTags.SEARCH_BUTTON),
                ) {
                    MaterialSymbol(MaterialSymbols.Search, contentDescription = stringResource(Res.string.search))
                }
            }
            if (screen is Screen.EntryDetail) {
                var menuExpanded by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        MaterialSymbol(
                            MaterialSymbols.MoreVert,
                            contentDescription = stringResource(Res.string.more_options),
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(Res.string.open_in_browser)) },
                            enabled = state.entryHref != null,
                            onClick = {
                                menuExpanded = false
                                state.openEntryInBrowser(screen.entryId)
                            },
                        )
                        // The experimental AI actions need both a host that can
                        // call the service and a key to pay for it; without
                        // either they are not offered.
                        if (state.platform.supportsFullTextFetch && state.hasDeepSeekKey) {
                            // Experimental: replaces the feed's body with the
                            // page's own text, read by the fetch service.
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (state.entryFullTextLoading) {
                                            stringResource(Res.string.fetching_full_post)
                                        } else {
                                            stringResource(Res.string.fetch_full_post)
                                        },
                                    )
                                },
                                enabled = state.entryHref != null && !state.entryFullTextLoading,
                                onClick = {
                                    menuExpanded = false
                                    state.fetchEntryFullText()
                                },
                            )
                            // Experimental: researches the topic and writes an
                            // executive summary of it. Takes a minute.
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (state.entryReportLoading) {
                                            stringResource(Res.string.preparing_report)
                                        } else {
                                            stringResource(Res.string.prepare_report)
                                        },
                                    )
                                },
                                enabled = state.entryTitle.isNotBlank() && !state.entryReportLoading,
                                onClick = {
                                    menuExpanded = false
                                    state.prepareEntryReport()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(Res.string.share)) },
                            onClick = {
                                menuExpanded = false
                                state.shareEntry()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (state.entryRead) {
                                        stringResource(Res.string.mark_as_unread)
                                    } else {
                                        stringResource(Res.string.mark_as_read)
                                    },
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                state.toggleEntryRead(screen.entryId)
                            },
                        )
                    }
                }
            }
            if (screen is Screen.Feeds) {
                var menuExpanded by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        MaterialSymbol(
                            MaterialSymbols.MoreVert,
                            contentDescription = stringResource(Res.string.more_options),
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(Res.string.browse_curated_feeds)) },
                            onClick = {
                                menuExpanded = false
                                state.navigate(Screen.CuratedFeeds)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(Res.string.import_opml)) },
                            onClick = {
                                menuExpanded = false
                                state.opmlImportDialogVisible = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(Res.string.export_opml)) },
                            onClick = {
                                menuExpanded = false
                                state.opmlExportRequested = true
                            },
                        )
                    }
                }
            }
        },
    )
}

/**
 * The app bar's sync action.
 *
 * It stays enabled — and therefore focusable — while a run is under way, and a
 * click during a run is ignored instead. Disabling the focused button drops
 * keyboard focus out of [EntryShortcutHost], which silently kills the list's
 * Space/S/B shortcuts after every update until something inside the list is
 * clicked again. The spinner still shows that the run is in progress.
 */
@Composable
internal fun SyncAction(
    running: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    IconButton(
        onClick = { if (!running) onClick() },
        modifier = modifier.testTag(TestTags.SYNC_BUTTON),
    ) {
        if (running) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
            )
        } else {
            MaterialSymbol(MaterialSymbols.Sync, contentDescription = stringResource(Res.string.sync))
        }
    }
}

@Composable
private fun BottomBar(state: AppState, screen: Screen) {
    NavigationBar(Modifier.testTag(TestTags.BOTTOM_BAR)) {
        NavigationBarItem(
            selected = screen is Screen.Entries && screen.list !is EntriesList.Bookmarked,
            onClick = { state.navigateRoot(Screen.Entries(EntriesList.Unread)) },
            icon = { MaterialSymbol(MaterialSymbols.Newspaper, contentDescription = null) },
            label = { Text(stringResource(Res.string.unread)) },
            colors = vestiNavItemColors,
            modifier = Modifier.testTag(TestTags.navTab("unread")),
        )
        NavigationBarItem(
            selected = screen is Screen.Entries && screen.list is EntriesList.Bookmarked,
            onClick = { state.navigateRoot(Screen.Entries(EntriesList.Bookmarked)) },
            icon = { MaterialSymbol(MaterialSymbols.Bookmark, contentDescription = null) },
            label = { Text(stringResource(Res.string.saved)) },
            colors = vestiNavItemColors,
            modifier = Modifier.testTag(TestTags.navTab("saved")),
        )
        NavigationBarItem(
            selected = screen is Screen.Feeds ||
                screen is Screen.CuratedFeeds ||
                screen is Screen.CuratedCollection,
            onClick = { state.navigateRoot(Screen.Feeds) },
            icon = { MaterialSymbol(MaterialSymbols.RssFeed, contentDescription = null) },
            label = { Text(stringResource(Res.string.feeds)) },
            colors = vestiNavItemColors,
            modifier = Modifier.testTag(TestTags.navTab("feeds")),
        )
        // The Tags and Podcasts tabs are opt-in, so they appear as soon as their
        // setting flips (the bar reads conf, which is Compose state).
        if (state.conf.showTagsTab) {
            NavigationBarItem(
                selected = screen is Screen.Tags,
                onClick = { state.navigateRoot(Screen.Tags) },
                icon = { MaterialSymbol(MaterialSymbols.Label, contentDescription = null) },
                label = { Text(stringResource(Res.string.tags)) },
                colors = vestiNavItemColors,
                modifier = Modifier.testTag(TestTags.navTab("tags")),
            )
        }
        // The Podcasts tab is on by default but only shown when a feed actually
        // has audio enclosures, so readers without podcast feeds don't get it.
        if (state.conf.showPodcastsTab && state.hasPodcasts) {
            NavigationBarItem(
                selected = screen is Screen.Podcasts,
                onClick = { state.navigateRoot(Screen.Podcasts) },
                icon = { MaterialSymbol(MaterialSymbols.Podcasts, contentDescription = null) },
                label = { Text(stringResource(Res.string.podcasts)) },
                colors = vestiNavItemColors,
                modifier = Modifier.testTag(TestTags.navTab("podcasts")),
            )
        }
        NavigationBarItem(
            selected = screen is Screen.Settings,
            onClick = { state.navigateRoot(Screen.Settings) },
            icon = { MaterialSymbol(MaterialSymbols.Settings, contentDescription = null) },
            label = { Text(stringResource(Res.string.settings)) },
            colors = vestiNavItemColors,
            modifier = Modifier.testTag(TestTags.navTab("settings")),
        )
    }
}
