@file:OptIn(ExperimentalMaterial3Api::class)

package org.vestifeed.ui.screens

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.vestifeed.db.table.ConfTable
import org.vestifeed.parser.AtomLinkRel
import org.vestifeed.platform.proxiedUrl
import org.vestifeed.ui.AppState
import org.vestifeed.ui.EntriesList
import org.vestifeed.ui.RetryingAsyncImage
import org.vestifeed.ui.Screen
import org.vestifeed.ui.TestTags
import org.vestifeed.ui.entries.EntryRow
import org.vestifeed.ui.entries.emptyMessage
import org.vestifeed.ui.entries.entrySubtitle
import org.vestifeed.ui.entries.isAwaitingSync
import org.vestifeed.ui.entries.load
import org.vestifeed.ui.entries.removesOnBookmark
import org.vestifeed.ui.entries.removesOnRead
import org.vestifeed.ui.entries.toRow
import org.vestifeed.ui.icons.MaterialSymbol
import org.vestifeed.ui.icons.MaterialSymbols
import org.vestifeed.ui.resources.Res
import org.vestifeed.ui.resources.add_feed_by_url
import org.vestifeed.ui.resources.bookmark
import org.vestifeed.ui.resources.browse_curated_feeds
import org.vestifeed.ui.resources.empty_unread_description
import org.vestifeed.ui.resources.mark_as_read
import org.vestifeed.ui.resources.remove_bookmark
import org.vestifeed.ui.resources.sync_failed
import org.vestifeed.ui.resources.syncing_your_feeds
import org.vestifeed.ui.resources.syncing_your_feeds_description
import org.vestifeed.ui.resources.you_have_no_feeds
import org.vestifeed.sync.SyncReason

/** The reading width of the list, centered on wide (desktop) windows. */
private val ContentWidth = 760.dp

/** The card grid may be a little wider so two cards per row stay comfortable. */
private val GridMaxWidth = 900.dp

/** Below this card width the grid falls back to a single column. */
private val GridMinCellWidth = 320.dp

/**
 * Swipe-to-mark-read / swipe-to-bookmark is enabled on compact layouts (a
 * single column), where horizontal dragging is not competing with a grid.
 */
private val SwipeMaxWidth = 600.dp

/**
 * How far the card must travel before the release commits the action, as a
 * fraction of the card's width. Matches the native `ItemTouchHelper` default
 * `getSwipeThreshold` of 0.5.
 */
private const val SwipeCommitFraction = 0.5f

/**
 * A flick released at least this fast — and in the direction the card was
 * dragged — commits the swipe even when the card never travelled past
 * [SwipeCommitFraction] of its width. Short, sharp gestures carry their intent
 * in the velocity, not the distance.
 *
 * 125 dp/s is Material 3's `SwipeToDismissBox` velocity threshold; the native
 * `ItemTouchHelper` default is 120 dp/s. The earlier 1000 dp/s here was about
 * eight times too high, so an ordinary flick sprang back instead of committing
 * and the swipe only fired after a long drag — the main reason the gesture
 * felt broken.
 */
private val SwipeEscapeVelocity = 125.dp

/**
 * How much of the previous viewport stays visible after a Page Up/Down press,
 * matching the reader's page step so a page turn keeps a little context.
 */
private val PageScrollOverlap = 64.dp

/**
 * How often to check for OG preview images downloaded by the background
 * fetcher while this screen is open.
 */
private val OgImagePollInterval = 5.seconds

/**
 * A list of entries (unread, bookmarks or a feed's). Compact cards: a preview
 * image on the left, the title and metadata in the middle. Read entries are
 * dimmed; bookmarking is done with a swipe on compact layouts.
 */
@Composable
internal fun EntriesScreen(
    state: AppState,
    screen: Screen.Entries,
    shortcuts: EntryListShortcuts,
) {
    val scope = rememberCoroutineScope()
    // Keyed on the list: switching tabs starts from an empty loading state
    // instead of rendering the previous list's rows while the new query runs.
    var rows by remember(screen.list) { mutableStateOf<List<EntryRow>>(emptyList()) }
    var bookmarked by remember(screen.list) { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var feedCount by remember(screen.list) { mutableStateOf(0) }
    var loading by remember(screen.list) { mutableStateOf(true) }
    var refreshKey by remember { mutableStateOf(0) }
    var wasRunning by remember { mutableStateOf(false) }
    // Kept true from the moment a sync ends until the reload it triggers has
    // landed, so the frame in between cannot show an empty database as "no
    // feeds" before the pulled-in entries are read back.
    var reloadPending by remember { mutableStateOf(false) }

    val running by state.sync.running.collectAsState()
    val lastError by state.sync.lastError.collectAsState()
    val lastRun by state.sync.lastRun.collectAsState()

    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    var scrollToTopPending by remember { mutableStateOf(false) }
    var handledRunId by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(screen.list, state.conf, refreshKey) {
        loading = true
        try {
            val loaded = state.withDb { screen.list.load(state.db) }
            rows = loaded.map { it.toRow(state.conf) }
            bookmarked = loaded.associate { it.id to it.extBookmarked }
            feedCount = state.withDb { state.db.feed.selectAll().size }
            state.refreshUnreadCount()
            state.refreshBookmarkedCount()
        } finally {
            // A key change cancels this effect; do not let the cancelled old
            // load clear the loading state of the replacement effect.
            if (currentCoroutineContext().isActive) {
                loading = false
                reloadPending = false
            }
        }
    }

    // Reload once a background sync finishes so newly synced entries appear.
    LaunchedEffect(running) {
        if (wasRunning && !running) {
            reloadPending = true
            refreshKey++
        }
        wasRunning = running
    }

    // A user-requested sync always returns to the top so the newly fetched
    // entries are visible. A startup sync does so only when it actually added
    // entries; otherwise the reader keeps their position.
    LaunchedEffect(lastRun) {
        val run = lastRun ?: return@LaunchedEffect
        if (run.id == handledRunId) return@LaunchedEffect
        handledRunId = run.id
        if (shouldScrollToTopFor(run.reason, run.newEntries)) {
            scrollToTopPending = true
        }
    }

    // The OG fetch runs in the background with no callback, so poll the count
    // of entries whose preview image landed since this screen opened and
    // reload when it grows. Without this, images downloaded after the initial
    // load stay invisible until the next sync or a screen re-entry. The reload
    // is deliberately not gated on the sync running: the fetcher keeps landing
    // images *during* a sync, and holding the reload until the sync finishes
    // makes a whole run's worth of previews appear in a single frame.
    LaunchedEffect(screen.list) {
        val since = Clock.System.now()
        var seen = 0L
        while (true) {
            delay(OgImagePollInterval)
            val count = state.withDb { state.db.entry.countByOgImageFetchedAfter(since) }
            if (count != seen) {
                seen = count
                refreshKey++
            }
        }
    }

    val entriesView = state.conf.entriesView
    val pageScrollOverlap = with(LocalDensity.current) { PageScrollOverlap.toPx() }

    fun scrollPage(direction: Float) {
        val cards = entriesView == ConfTable.EntriesView.Cards
        val viewportHeight = if (cards) {
            gridState.layoutInfo.viewportSize.height
        } else {
            listState.layoutInfo.viewportSize.height
        }
        val step = (viewportHeight - pageScrollOverlap).coerceAtLeast(pageScrollOverlap)
        scope.launch {
            if (cards) {
                gridState.animateScrollBy(direction * step)
            } else {
                listState.animateScrollBy(direction * step)
            }
        }
    }

    // Wait for the post-sync reload to land before scrolling: when the list was
    // empty, the new rows do not exist yet. A request for an empty list is
    // cleared rather than left to fire on an unrelated later reload.
    ScrollToTopEffect(
        pending = scrollToTopPending && !loading && rows.isNotEmpty(),
        onHandled = { scrollToTopPending = false },
    ) {
        if (entriesView == ConfTable.EntriesView.Cards) {
            gridState.animateScrollToItem(0)
        } else {
            listState.animateScrollToItem(0)
        }
    }
    LaunchedEffect(scrollToTopPending, loading) {
        if (scrollToTopPending && !loading && rows.isEmpty()) {
            scrollToTopPending = false
        }
    }

    // While the first sync is still filling an empty database, the Unread list
    // is legitimately empty. Show that a sync is under way rather than the
    // "You have no feeds yet" empty state, which would misrepresent an account
    // whose feeds simply have not landed yet. The pending reload is included so
    // the placeholder survives until the pulled-in entries are actually read.
    val awaitingSync = screen.list.isAwaitingSync(
        syncPending = running || wasRunning || reloadPending,
        rowCount = rows.size,
        feedCount = feedCount,
    )

    // Removing the row that was partly scrolled off at the top leaves the next
    // row at the same offset, so its top edge stays hidden. Snap the list back
    // to the very top instead. Removing a row further down keeps the position.
    fun snapToTopIfRemovingFirstVisibleRow(row: EntryRow) {
        if (entriesView == ConfTable.EntriesView.Cards) {
            val removedRow = gridState.layoutInfo.visibleItemsInfo
                .firstOrNull { it.key == row.id }?.row
            val partlyScrolled = shouldSnapToTopAfterRemoval(
                firstVisibleItemIndex = gridState.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = gridState.firstVisibleItemScrollOffset,
                removedItemRow = removedRow,
            )
            if (partlyScrolled) gridState.requestScrollToItem(0, 0)
        } else {
            val removedRow = if (
                listState.layoutInfo.visibleItemsInfo.firstOrNull()?.key == row.id
            ) {
                0
            } else {
                null
            }
            val partlyScrolled = shouldSnapToTopAfterRemoval(
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                firstVisibleItemScrollOffset = listState.firstVisibleItemScrollOffset,
                removedItemRow = removedRow,
            )
            if (partlyScrolled) listState.requestScrollToItem(0, 0)
        }
    }

    fun onEntryClick(row: EntryRow) {
        scope.launch {
            if (!row.read) {
                state.withDb { state.db.entry.updateReadAndReadSynced(row.id, true, false) }
                // Reflect the read state right away, just like the explicit
                // mark-as-read action: opening in the browser keeps this screen
                // visible, so waiting for a sync would leave the row unread.
                rows = if (screen.list.removesOnRead()) {
                    snapToTopIfRemovingFirstVisibleRow(row)
                    rows.filterNot { it.id == row.id }
                } else {
                    rows.map { if (it.id == row.id) it.copy(read = true) else it }
                }
                refreshKey++
                state.refreshUnreadCount()
                state.sync.pushInBackground()
            }
            val href = if (row.openInBrowser) state.withDb { alternateHref(state, row.id) } else null
            if (href != null) {
                state.platform.openUrl(href, row.useBuiltInBrowser)
            } else {
                state.navigate(Screen.EntryDetail(row.id))
            }
        }
    }

    fun onEntryBookmark(row: EntryRow) {
        scope.launch {
            val next = bookmarked[row.id] != true
            state.withDb { state.db.entry.updateBookmarkedAndBookmarkedSynced(row.id, next, false) }
            bookmarked = bookmarked + (row.id to next)
            // The Unread list drops newly bookmarked entries; Saved drops
            // un-bookmarked ones. Other lists keep the entry.
            val leavesList = when (screen.list) {
                EntriesList.Unread -> next
                EntriesList.Bookmarked -> !next
                is EntriesList.BelongToTag -> next
                else -> false
            }
            if (leavesList) {
                snapToTopIfRemovingFirstVisibleRow(row)
                rows = rows.filterNot { it.id == row.id }
            }
            state.refreshUnreadCount()
            state.refreshBookmarkedCount()
            state.sync.pushInBackground()
        }
    }

    fun onEntryMarkRead(row: EntryRow) {
        scope.launch {
            state.withDb { state.db.entry.updateReadAndReadSynced(row.id, true, false) }
            // Update the list right away: the unread list drops the entry,
            // the others just dim it. A fast sync can finish between frames, so
            // we cannot rely on the running-state reload to do this.
            rows = if (screen.list.removesOnRead()) {
                snapToTopIfRemovingFirstVisibleRow(row)
                rows.filterNot { it.id == row.id }
            } else {
                rows.map { if (it.id == row.id) it.copy(read = true) else it }
            }
            refreshKey++
            state.refreshUnreadCount()
            state.sync.pushInBackground()
        }
    }

    // The entry the Space shortcut acts on: the first item in the viewport's
    // reading order. Asked of the lazy layout rather than taken from rows.first()
    // so a scrolled list marks the entry at the top of what is on screen, not
    // one the reader has scrolled past.
    fun topmostVisibleEntry(): EntryRow? {
        val key = if (entriesView == ConfTable.EntriesView.Cards) {
            gridState.layoutInfo.visibleItemsInfo.firstOrNull()?.key
        } else {
            listState.layoutInfo.visibleItemsInfo.firstOrNull()?.key
        }
        return rows.firstOrNull { it.id == key }
    }

    // Publish the shortcuts after each composition so they always act on the
    // rows and list layout currently on screen. The app-wide handler outlives
    // this composable, so it must not be left pointing at a list that is gone.
    SideEffect {
        shortcuts.markTopRead = if (screen.list is EntriesList.Unread) {
            { topmostVisibleEntry()?.let { onEntryMarkRead(it) } }
        } else {
            null
        }
        shortcuts.toggleTopBookmark = {
            topmostVisibleEntry()?.let { onEntryBookmark(it) }
        }
        shortcuts.pageUp = { scrollPage(-1f) }
        shortcuts.pageDown = { scrollPage(1f) }
    }
    DisposableEffect(shortcuts) {
        onDispose { shortcuts.clear() }
    }

    Column(Modifier.fillMaxSize().testTag(TestTags.ENTRIES_SCREEN)) {
        lastError?.let {
            Text(
                text = stringResource(Res.string.sync_failed, it),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .widthIn(max = ContentWidth)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        RefreshableEntriesList(
            enabled = state.platform.supportsPullToRefresh,
            // The sync placeholder below carries its own progress indicator, so
            // suppress the pull-to-refresh one while it is up to avoid showing
            // two spinners at once.
            isRefreshing = running && !awaitingSync,
            onRefresh = {
                state.sync.clearError()
                state.sync.runInBackground(SyncReason.User)
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                val swipesEnabled = maxWidth < SwipeMaxWidth
                // Keep the content column centred while the scrollable itself
                // fills the whole area between the app and navigation bars, so
                // the wheel works in the side gutters too.
                val gridSidePadding = ((maxWidth - GridMaxWidth) / 2).coerceAtLeast(0.dp) + 8.dp
                val listSidePadding = ((maxWidth - ContentWidth) / 2).coerceAtLeast(0.dp) + 4.dp

                when {
                    awaitingSync -> EmptyPullableContainer { SyncingUnreadState() }

                    loading && rows.isEmpty() -> EmptyPullableContainer {
                        CircularProgressIndicator()
                    }

                    rows.isEmpty() && screen.list is EntriesList.Unread && feedCount == 0 ->
                        EmptyPullableContainer {
                            EmptyUnreadState(
                                onAddFeed = {
                                    state.navigateRoot(Screen.Feeds)
                                    state.addFeedDialogVisible = true
                                },
                                onBrowseCurated = { state.navigateRoot(Screen.CuratedFeeds) },
                            )
                        }

                    rows.isEmpty() -> EmptyPullableContainer {
                        Text(
                            text = stringResource(screen.list.emptyMessage(feedCount)),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    entriesView == ConfTable.EntriesView.Cards -> LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = GridMinCellWidth),
                        state = gridState,
                        modifier = Modifier.fillMaxSize().testTag(TestTags.ENTRY_LIST),
                        contentPadding = PaddingValues(
                            start = gridSidePadding,
                            end = gridSidePadding,
                            top = 8.dp,
                            bottom = 8.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        gridItems(rows, key = { it.id }) { row ->
                            val subtitle = entrySubtitle(
                                row = row,
                                showAuthor = state.conf.showAuthorName,
                                language = state.conf.language,
                            )
                            SwipeableEntry(
                                enabled = swipesEnabled,
                                markReadRemoves = screen.list.removesOnRead(),
                                bookmarkRemoves = screen.list.removesOnBookmark(),
                                onMarkRead = { onEntryMarkRead(row) },
                                onToggleBookmark = { onEntryBookmark(row) },
                                modifier = Modifier.animateItem(),
                            ) {
                                EntryGridCard(
                                    row = row,
                                    subtitle = subtitle,
                                    isBookmarked = bookmarked[row.id] == true,
                                    onClick = { onEntryClick(row) },
                                    onToggleBookmark = { onEntryBookmark(row) },
                                    onMarkRead = { onEntryMarkRead(row) },
                                    showActions = !swipesEnabled,
                                    showMarkRead = screen.list !is EntriesList.Bookmarked,
                                    modifier = Modifier.testTag(TestTags.entry(row.id)),
                                )
                            }
                        }
                    }

                    else -> LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().testTag(TestTags.ENTRY_LIST),
                        contentPadding = PaddingValues(
                            start = listSidePadding,
                            end = listSidePadding,
                            top = 8.dp,
                            bottom = 8.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(rows, key = { it.id }) { row ->
                            val subtitle = entrySubtitle(
                                row = row,
                                showAuthor = state.conf.showAuthorName,
                                language = state.conf.language,
                            )
                            SwipeableEntry(
                                enabled = swipesEnabled,
                                markReadRemoves = screen.list.removesOnRead(),
                                bookmarkRemoves = screen.list.removesOnBookmark(),
                                onMarkRead = { onEntryMarkRead(row) },
                                onToggleBookmark = { onEntryBookmark(row) },
                                modifier = Modifier.animateItem(),
                            ) {
                                EntryListCard(
                                    row = row,
                                    subtitle = subtitle,
                                    isBookmarked = bookmarked[row.id] == true,
                                    onClick = { onEntryClick(row) },
                                    onToggleBookmark = { onEntryBookmark(row) },
                                    onMarkRead = { onEntryMarkRead(row) },
                                    showActions = !swipesEnabled,
                                    showMarkRead = screen.list !is EntriesList.Bookmarked,
                                    modifier = Modifier.testTag(TestTags.entry(row.id)),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Scrolls to the first item once [pending] becomes true, then calls
 * [onHandled]. The list/grid choice lives in the caller, so this part can be
 * exercised by a UI test.
 */
@Composable
internal fun ScrollToTopEffect(
    pending: Boolean,
    onHandled: () -> Unit,
    scroll: suspend () -> Unit,
) {
    LaunchedEffect(pending) {
        if (!pending) return@LaunchedEffect
        scroll()
        onHandled()
    }
}

/**
 * Whether a completed sync should return the list to the top. A user-requested
 * sync always does; a startup sync only when it brought new entries.
 */
internal fun shouldScrollToTopFor(reason: SyncReason, newEntries: Long): Boolean = when (reason) {
    SyncReason.User -> true
    SyncReason.Startup -> newEntries > 0
    SyncReason.Background -> false
}

/**
 * Whether removing [removedItemRow] from the first visible row should snap the
 * list back to the top. This only applies when the list is scrolled a little
 * into its first row: the row that replaces the removed one would otherwise
 * inherit the same offset and start partly hidden. Removing a row from any
 * later row, or removing a first-row item while the list is already fully at
 * the top, leaves the scroll position alone.
 */
internal fun shouldSnapToTopAfterRemoval(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    removedItemRow: Int?,
): Boolean = firstVisibleItemIndex == 0 &&
    firstVisibleItemScrollOffset > 0 &&
    removedItemRow == 0

/**
 * The entry-list container. On hosts with a touch pull gesture it wraps the
 * content in a [PullToRefreshBox]; on desktop, which has none, it is a plain
 * [Box] and refreshing happens from the app bar.
 */
@Composable
private fun RefreshableEntriesList(
    enabled: Boolean,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    if (enabled) {
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = onRefresh,
            modifier = modifier,
            content = content,
        )
    } else {
        Box(modifier = modifier, content = content)
    }
}

/**
 * Centres an empty/loading state in a one-item [LazyColumn].
 *
 * Pull-to-refresh listens for nested scroll events, and a plain [Box] does not
 * emit them, so an empty list would ignore the pull gesture entirely. A lazy
 * list with one full-size item participates in the gesture even though there is
 * nothing to scroll, which is what makes "pull to fetch overnight news" work
 * from the empty state.
 */
@Composable
internal fun EmptyPullableContainer(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    LazyColumn(modifier = modifier.fillMaxSize()) {
        item {
            Box(
                modifier = Modifier.fillParentMaxSize(),
                contentAlignment = Alignment.Center,
                content = content,
            )
        }
    }
}

/**
 * The actionable empty state on the Unread tab when there are no feeds at all:
 * sends the reader to the Feeds tab to add one by URL, or into the embedded
 * curated collection.
 */
@Composable
private fun EmptyUnreadState(
    onAddFeed: () -> Unit,
    onBrowseCurated: () -> Unit,
) {
    Column(
        modifier = Modifier.widthIn(max = 420.dp).padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        MaterialSymbol(
            glyph = MaterialSymbols.RssFeed,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            size = 48.sp,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(Res.string.you_have_no_feeds),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(Res.string.empty_unread_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onAddFeed) { Text(stringResource(Res.string.add_feed_by_url)) }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onBrowseCurated) {
            Text(stringResource(Res.string.browse_curated_feeds))
        }
    }
}

/**
 * The placeholder on the Unread tab while the first sync is still filling an
 * empty database. It replaces the empty state so a just-signed-in reader sees
 * that their feeds are on the way instead of "You have no feeds yet".
 */
@Composable
private fun SyncingUnreadState() {
    Column(
        modifier = Modifier.widthIn(max = 420.dp).padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator()
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(Res.string.syncing_your_feeds),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(Res.string.syncing_your_feeds_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

private suspend fun alternateHref(state: AppState, entryId: String): String? {
    val links = state.db.link.selectByEntryId(entryId)
    return links.firstOrNull {
        it.rel == AtomLinkRel.Alternate && it.type?.startsWith("text/html") == true
    }?.href ?: links.firstOrNull { it.rel == AtomLinkRel.Alternate }?.href
}

/**
 * Wraps an entry card with the compact-layout swipe gestures: drag right to
 * bookmark, drag left to mark as read.
 *
 * The card follows the finger and nothing is decided until the gesture ends:
 * released past half a card width, the card animates the rest of the way out
 * and the action runs (the row is then removed, or the card springs back when
 * the action keeps the entry); released short of that, it just springs back.
 *
 * The gesture locks to whichever axis dominates once touch slop is crossed, the
 * way the native `ItemTouchHelper` did: a drag that is more vertical than
 * horizontal is left to the list as a scroll, and once horizontal wins the card
 * follows the finger with no further dead zone. A release either past
 * [SwipeCommitFraction] of the card's width or flicked faster than
 * [SwipeEscapeVelocity] along the drag commits the action, so a short sharp
 * flick works even when the card barely moved.
 */
internal data class SwipeRelease(val commit: Boolean, val bookmark: Boolean)

/**
 * Decides how a released swipe settles, split out from [SwipeableEntry] so the
 * thresholds can be tested without a gesture.
 *
 * A flick commits when it exceeds [escapeVelocity] along the drag and is not
 * dominated by vertical movement — the native `ItemTouchHelper` matches the
 * velocity direction against the drag and requires |vx| > |vy| the same way —
 * so a quick flick works even when the card barely moved. Otherwise the release
 * commits only once the card passed [SwipeCommitFraction] of [width].
 */
internal fun resolveSwipeRelease(
    offset: Float,
    velocityX: Float,
    velocityY: Float,
    width: Float,
    escapeVelocity: Float,
): SwipeRelease {
    val flingingRight = velocityX >= escapeVelocity && velocityX > abs(velocityY)
    val flingingLeft = velocityX <= -escapeVelocity && -velocityX > abs(velocityY)
    val flinging = when {
        flingingRight -> offset >= 0f
        flingingLeft -> offset <= 0f
        else -> false
    }
    val bookmark = if (flinging) velocityX > 0f else offset > 0f
    val commit = flinging || (width > 0f && abs(offset) > width * SwipeCommitFraction)
    return SwipeRelease(commit = commit, bookmark = bookmark)
}

@Composable
private fun SwipeableEntry(
    enabled: Boolean,
    markReadRemoves: Boolean,
    bookmarkRemoves: Boolean,
    onMarkRead: () -> Unit,
    onToggleBookmark: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    if (!enabled) {
        Box(modifier) { content() }
        return
    }

    val scope = rememberCoroutineScope()
    var widthPx by remember { mutableStateOf(0f) }

    // The pointerInput block is keyed on Unit, so it keeps its first-composition
    // closure; read the actions through updated state so a recomposition's
    // fresher callbacks/values are the ones the settled swipe invokes.
    val currentOnMarkRead by rememberUpdatedState(onMarkRead)
    val currentOnToggleBookmark by rememberUpdatedState(onToggleBookmark)
    val currentMarkReadRemoves by rememberUpdatedState(markReadRemoves)
    val currentBookmarkRemoves by rememberUpdatedState(bookmarkRemoves)

    // The offset is written synchronously by the drag so a quick lift can never
    // leave a pending coroutine to race the release animation (the Animatable
    // mutex would let one cancel the other and freeze the card mid-drag).
    var offset by remember { mutableFloatStateOf(0f) }
    var settleJob by remember { mutableStateOf<Job?>(null) }

    // The composition reads the offset only through this derived state, so a
    // drag frame that merely moves the card does not recompose its content.
    val swiping by remember { derivedStateOf { offset != 0f } }
    val markingRead by remember { derivedStateOf { offset < 0f } }

    Box(
        modifier = modifier
            .onGloballyPositioned { widthPx = it.size.width.toFloat() }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val touchSlop = viewConfiguration.touchSlop
                    val escapeVelocity = SwipeEscapeVelocity.toPx()
                    val velocityTracker = VelocityTracker()
                    velocityTracker.addPointerInputChange(down)
                    var total = Offset.Zero
                    var dragging = false

                    // Wait for the gesture to clear touch slop, then hand it to
                    // the axis with the larger movement. A drag that is more
                    // vertical is left untouched so the list scrolls; a
                    // horizontal one is locked in for the rest of the gesture
                    // and never given back.
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed) break
                        velocityTracker.addPointerInputChange(change)
                        if (change.changedToUpIgnoreConsumed()) {
                            if (dragging) change.consume()
                            break
                        }

                        val delta = change.positionChange()
                        if (!dragging) {
                            total += delta
                            val horizontal = abs(total.x)
                            val vertical = abs(total.y)
                            if (horizontal < touchSlop && vertical < touchSlop) continue
                            if (vertical >= horizontal) {
                                // A real vertical scroll is under way: stop
                                // watching and leave the rest of the gesture
                                // to the list.
                                break
                            }
                            dragging = true
                            settleJob?.cancel()
                            settleJob = null
                            change.consume()
                            // Catch the card up to the distance already
                            // travelled, so it tracks the finger at once
                            // instead of lagging a slop behind.
                            offset = total.x.coerceIn(-widthPx, widthPx)
                        } else {
                            change.consume()
                            offset = (offset + delta.x).coerceIn(-widthPx, widthPx)
                        }
                    }

                    if (dragging) {
                        val limit = widthPx
                        val current = offset
                        val velocity = velocityTracker.calculateVelocity()
                        val release = resolveSwipeRelease(
                            offset = current,
                            velocityX = velocity.x,
                            velocityY = velocity.y,
                            width = limit,
                            escapeVelocity = escapeVelocity,
                        )
                        settleJob?.cancel()
                        settleJob = scope.launch {
                            if (release.commit) {
                                // Finish the swipe, then act.
                                animate(
                                    initialValue = current,
                                    targetValue = if (release.bookmark) limit else -limit,
                                    animationSpec = tween(durationMillis = 180),
                                ) { value, _ -> offset = value }
                                if (release.bookmark) currentOnToggleBookmark() else currentOnMarkRead()
                                val keeps = if (release.bookmark) {
                                    !currentBookmarkRemoves
                                } else {
                                    !currentMarkReadRemoves
                                }
                                if (keeps) {
                                    animate(offset, 0f, animationSpec = spring()) { value, _ -> offset = value }
                                }
                            } else {
                                animate(current, 0f, animationSpec = spring()) { value, _ -> offset = value }
                            }
                        }
                    }
                }
            },
    ) {
        if (swiping) {
            SwipeBackground(
                markingRead = markingRead,
                modifier = Modifier.matchParentSize(),
            )
        }
        Box(Modifier.offset { IntOffset(offset.roundToInt(), 0) }) {
            content()
        }
    }
}

@Composable
private fun SwipeBackground(markingRead: Boolean, modifier: Modifier = Modifier) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (markingRead) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        contentColor = if (markingRead) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        },
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
            contentAlignment = if (markingRead) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            MaterialSymbol(
                glyph = if (markingRead) MaterialSymbols.Visibility else MaterialSymbols.BookmarkAdd,
                contentDescription = null,
            )
        }
    }
}

@Composable
private fun EntryListCard(
    row: EntryRow,
    subtitle: String,
    isBookmarked: Boolean,
    onClick: () -> Unit,
    onToggleBookmark: () -> Unit,
    onMarkRead: () -> Unit,
    showActions: Boolean,
    showMarkRead: Boolean,
    modifier: Modifier = Modifier,
) {
    val hasImage = row.showImage && row.imageUrl.isNotBlank()
    // Strip first: an image-only or empty HTML summary is non-blank as markup
    // but has no text, and showing it would reserve an invisible line.
    val previewText = if (row.showPreviewText) stripHtml(row.summary) else ""
    // Room for the floating action buttons; one button needs less than two.
    val actionsWidth = when {
        !showActions -> 16.dp
        showMarkRead -> 124.dp
        else -> 72.dp
    }

    OutlinedCard(
        modifier = modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        Box(Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxWidth()
                    .padding(
                        start = if (hasImage) 108.dp else 16.dp,
                        top = 16.dp,
                        end = actionsWidth,
                        bottom = 16.dp,
                    ),
            ) {
                Text(
                    text = row.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (row.read) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (previewText.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = previewText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (hasImage) {
                // Overlaid rather than placed in a Row: the text decides the
                // card height, and the image then stretches to match it, flush
                // with the card's top, left and bottom edges (the card's shape
                // clips the corners).
                Box(Modifier.matchParentSize()) {
                    RetryingAsyncImage(
                        model = proxiedUrl(row.imageUrl),
                        contentDescription = null,
                        contentScale = if (row.cropImage) ContentScale.Crop else ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(96.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    )
                }
            }

            // Wide layouts have no swipe gesture, so the list card offers the
            // same eye/bookmark buttons as the grid.
            if (showActions) {
                CardActionButtons(
                    isBookmarked = isBookmarked,
                    showMarkRead = showMarkRead,
                    onMarkRead = onMarkRead,
                    onToggleBookmark = onToggleBookmark,
                    onScrim = false,
                    modifier = Modifier.align(Alignment.CenterEnd).padding(8.dp),
                )
            }
        }
    }
}

@Composable
private fun EntryGridCard(
    row: EntryRow,
    subtitle: String,
    isBookmarked: Boolean,
    onClick: () -> Unit,
    onToggleBookmark: () -> Unit,
    onMarkRead: () -> Unit,
    showActions: Boolean,
    showMarkRead: Boolean,
    modifier: Modifier = Modifier,
) {
    val hasImage = row.showImage && row.imageUrl.isNotBlank()
    // Strip first: an image-only or empty HTML summary is non-blank as markup
    // but has no text, and showing it would reserve an invisible line.
    val previewText = if (row.showPreviewText) stripHtml(row.summary) else ""
    // Room for the floating action buttons; one button needs less than two.
    val actionsWidth = when {
        !showActions || hasImage -> 16.dp
        showMarkRead -> 124.dp
        else -> 72.dp
    }

    OutlinedCard(
        modifier = modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        Box(Modifier.fillMaxWidth()) {
            Column {
                if (hasImage) {
                    // Media on top, flush with the card's edges. Cropping forces
                    // the fixed 16:9 band; otherwise the band takes the image's
                    // own aspect ratio, so a full width shows the whole picture.
                    var aspectRatio by remember(row.imageUrl) { mutableStateOf<Float?>(null) }
                    RetryingAsyncImage(
                        model = proxiedUrl(row.imageUrl),
                        contentDescription = null,
                        contentScale = if (row.cropImage) ContentScale.Crop else ContentScale.Fit,
                        onSuccess = { success ->
                            val image = success.result.image
                            if (image.width > 0 && image.height > 0) {
                                aspectRatio = image.width.toFloat() / image.height.toFloat()
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(
                                if (row.cropImage) 16f / 9f else aspectRatio ?: (16f / 9f),
                            )
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                    )
                }
                Column(
                    modifier = Modifier.padding(
                        start = 16.dp,
                        top = 16.dp,
                        end = actionsWidth,
                        bottom = 16.dp,
                    ),
                ) {
                    Text(
                        text = row.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (row.read) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (previewText.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = previewText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // In the single-column layout the dismiss/bookmark swipes cover
            // these, so hide them to keep the card clean. Without a preview
            // image the card is just text, so the buttons sit against the right
            // edge, vertically centred; over an image they stay top-right.
            if (showActions) {
                CardActionButtons(
                    isBookmarked = isBookmarked,
                    showMarkRead = showMarkRead,
                    onMarkRead = onMarkRead,
                    onToggleBookmark = onToggleBookmark,
                    onScrim = hasImage,
                    modifier = Modifier
                        .align(if (hasImage) Alignment.TopEnd else Alignment.CenterEnd)
                        .padding(8.dp),
                )
            }
        }
    }
}

/**
 * The eye/bookmark action pair for an entry. Shared by the grid and list
 * layouts so both offer the same actions wherever the swipe gesture is not
 * available.
 */
@Composable
private fun CardActionButtons(
    isBookmarked: Boolean,
    showMarkRead: Boolean,
    onMarkRead: () -> Unit,
    onToggleBookmark: () -> Unit,
    onScrim: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showMarkRead) {
            CardActionButton(
                glyph = MaterialSymbols.Visibility,
                contentDescription = stringResource(Res.string.mark_as_read),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                onScrim = onScrim,
                onClick = onMarkRead,
            )
        }
        CardActionButton(
            glyph = if (isBookmarked) MaterialSymbols.Bookmark else MaterialSymbols.BookmarkAdd,
            filled = isBookmarked,
            contentDescription = if (isBookmarked) {
                stringResource(Res.string.remove_bookmark)
            } else {
                stringResource(Res.string.bookmark)
            },
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            onScrim = onScrim,
            onClick = onToggleBookmark,
        )
    }
}

/**
 * An icon button for the entry cards. In the card grid it may sit over the
 * preview image, so [onScrim] adds a translucent circular backdrop to keep it
 * legible on any image.
 */
@Composable
private fun CardActionButton(
    glyph: String,
    contentDescription: String,
    tint: Color,
    onScrim: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
) {
    if (onScrim) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.55f),
            contentColor = Color.White,
            modifier = modifier,
        ) {
            IconButton(onClick = onClick) {
                MaterialSymbol(glyph, contentDescription, tint = Color.White, filled = filled)
            }
        }
    } else {
        IconButton(onClick = onClick, modifier = modifier) {
            MaterialSymbol(glyph, contentDescription, tint = tint, filled = filled)
        }
    }
}
