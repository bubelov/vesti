@file:OptIn(ExperimentalMaterial3Api::class)

package org.vestifeed.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.vestifeed.backend.backend
import org.vestifeed.db.table.ConfTable
import org.vestifeed.db.table.FeedTable
import org.vestifeed.feedsettings.withOpmlOverrides
import org.vestifeed.opml.OpmlDocument
import org.vestifeed.opml.OpmlOutline
import org.vestifeed.opml.OpmlVersion
import org.vestifeed.opml.leafOutlines
import org.vestifeed.opml.toOpml
import org.vestifeed.opml.toXml
import org.vestifeed.parser.AtomLinkRel
import org.vestifeed.ui.AppState
import org.vestifeed.ui.EntriesList
import org.vestifeed.ui.Screen
import org.vestifeed.ui.TestTags
import org.vestifeed.ui.icons.MaterialSymbol
import org.vestifeed.ui.icons.MaterialSymbols
import org.vestifeed.ui.resources.Res
import org.vestifeed.ui.resources.add
import org.vestifeed.ui.resources.add_feed
import org.vestifeed.ui.resources.add_feed_by_url
import org.vestifeed.ui.resources.add_feed_description
import org.vestifeed.ui.resources.added_feed
import org.vestifeed.ui.resources.browse_curated_feeds
import org.vestifeed.ui.resources.cancel
import org.vestifeed.ui.resources.empty_feeds_description
import org.vestifeed.ui.resources.feed_options
import org.vestifeed.ui.resources.feed_settings
import org.vestifeed.ui.resources.feed_url
import org.vestifeed.ui.resources.import_label
import org.vestifeed.ui.resources.import_opml
import org.vestifeed.ui.resources.import_opml_description
import org.vestifeed.ui.resources.imported_feeds_count
import org.vestifeed.ui.resources.no_feeds_yet
import org.vestifeed.ui.resources.no_unread_entries
import org.vestifeed.ui.resources.opml_xml
import org.vestifeed.util.toUrl
import org.vestifeed.util.withHttpsScheme
import org.vestifeed.sync.SyncReason
import org.vestifeed.ui.resources.remove_feed
import org.vestifeed.ui.resources.removed_feed
import org.vestifeed.ui.resources.unread_entry_count

/** The reading width of the screen's content, centered on wide (desktop) windows. */
private val ContentWidth = 720.dp

/**
 * Feed management: follow a new feed, browse the subscriptions with their unread
 * counts, and import/export OPML. The primary content (the feed list) gets the
 * most space; the OPML tools are tucked behind a toggle so they don't dominate.
 */
@Composable
fun FeedsScreen(state: AppState) {
    val scope = rememberCoroutineScope()
    var feeds by remember { mutableStateOf<List<FeedTable.Feed>>(emptyList()) }
    var unread by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    val newFeedField = remember { TextFieldState("") }
    var dialogError by remember { mutableStateOf<String?>(null) }
    val opmlField = remember { TextFieldState("") }
    var opmlError by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var messageIsError by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableStateOf(0) }
    var wasRunning by remember { mutableStateOf(false) }
    val running by state.sync.running.collectAsState()

    LaunchedEffect(running) {
        if (wasRunning && !running) refreshKey++
        wasRunning = running
    }

    suspend fun reload() {
        // Two queries for the whole screen: the feeds themselves, and one
        // grouped count of unread entries per feed (rather than one query per
        // feed that loaded each entry just to count it). Both run in a single
        // dispatcher hop.
        val (loadedFeeds, counts) = state.withDb {
            state.db.feed.selectAll() to state.db.entry.selectUnreadCountsByFeedId()
        }
        feeds = loadedFeeds
        unread = counts
    }

    LaunchedEffect(refreshKey) { reload() }

    // Editing either dialog's field invalidates its previous error.
    LaunchedEffect(newFeedField) {
        snapshotFlow { newFeedField.text.toString() }
            .drop(1)
            .collect { dialogError = null }
    }
    LaunchedEffect(opmlField) {
        snapshotFlow { opmlField.text.toString() }
            .drop(1)
            .collect { opmlError = null }
    }

    // The add-feed dialog is owned by the app bar; drop the request when this
    // screen leaves so it doesn't pop up on the next visit.
    DisposableEffect(Unit) {
        onDispose {
            state.addFeedDialogVisible = false
            state.opmlImportDialogVisible = false
            state.opmlExportRequested = false
        }
    }

    fun addFeed() {
        scope.launch {
            busy = true
            dialogError = null
            message = null
            state.addFeedByUrl(newFeedField.text.toString())
                .onSuccess { feed ->
                    newFeedField.setTextAndPlaceCursorAtEnd("")
                    message = getString(Res.string.added_feed, feed.title)
                    messageIsError = false
                    refreshKey++
                    state.addFeedDialogVisible = false
                }
                .onFailure { dialogError = it.message ?: it.toString() }
            busy = false
        }
    }

    fun removeFeed(feedId: String, title: String) {
        scope.launch {
            busy = true
            message = null
            try {
                state.deleteFeed(feedId)
                message = getString(Res.string.removed_feed, title)
                messageIsError = false
                refreshKey++
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                message = t.message ?: t.toString()
                messageIsError = true
            } finally {
                busy = false
            }
        }
    }

    fun importOpml() {
        scope.launch {
            busy = true
            opmlError = null
            message = null
            try {
                val outlines = opmlField.text.toString().toOpml().leafOutlines()
                val feedBackend = backend(state.db, state.userAgent)
                var count = 0
                for (outline in outlines) {
                    val xmlUrl = outline.xmlUrl ?: continue
                    if (xmlUrl.isBlank()) continue
                    try {
                        val url = xmlUrl.trim().withHttpsScheme().toUrl()
                        val result = state.withDb { feedBackend.addFeed(url, null) }
                        val feed = result.feed.withOpmlOverrides(outline)
                        state.withDb {
                            state.db.transaction {
                                state.db.feed.insertOrReplace(feed)
                                val cachedLinks = state.db.link.selectByFeedId(feed.id)
                                cachedLinks
                                    .filter { cached ->
                                        result.feedLinks.none { fresh ->
                                            cached.href == fresh.href && cached.rel == fresh.rel
                                        }
                                    }
                                    .forEach { link ->
                                        link.id?.let { state.db.link.deleteById(it) }
                                    }
                                state.db.link.insertForFeed(feed.id, result.feedLinks)
                                val localStates = state.db.entry.selectLocalStatesByFeedId(feed.id)
                                val entries = result.entries.map { (entry, _) ->
                                    val local = localStates[entry.id]
                                    if (local == null) {
                                        entry
                                    } else {
                                        entry.copy(
                                            extRead = local.extRead,
                                            extReadSynced = local.extReadSynced,
                                            extBookmarked = local.extBookmarked,
                                            extBookmarkedSynced = local.extBookmarkedSynced,
                                        )
                                    }
                                }
                                state.db.entry.insertOrReplace(entries)
                                result.entries.forEach { (entry, entryLinks) ->
                                    state.db.link.reconcileForEntry(entry.id, entryLinks)
                                }
                            }
                        }
                        count++
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        // Skip feeds that fail to import; report the count.
                    }
                }
                opmlField.setTextAndPlaceCursorAtEnd("")
                state.refreshUnreadCount()
                state.refreshBookmarkedCount()
                state.refreshHasPodcasts()
                if (count > 0 && state.conf.backend == ConfTable.Backend.Miniflux) {
                    state.sync.runInBackground(SyncReason.Background)
                }
                message = getString(Res.string.imported_feeds_count, count)
                messageIsError = false
                refreshKey++
                state.opmlImportDialogVisible = false
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                opmlError = t.message ?: t.toString()
            } finally {
                busy = false
            }
        }
    }

    fun exportOpml() {
        scope.launch {
            val (loaded, linksByFeed) = state.withDb {
                val loaded = state.db.feed.selectAll()
                loaded to state.db.link.selectAllByFeedId(loaded.map { it.id })
            }
            val document = OpmlDocument(
                version = OpmlVersion.V_2_0,
                outlines = loaded.map { feed ->
                    val links = linksByFeed[feed.id].orEmpty()
                    OpmlOutline(
                        text = feed.title,
                        outlines = emptyList(),
                        xmlUrl = links.firstOrNull { it.rel == AtomLinkRel.Self }?.href,
                        htmlUrl = links.firstOrNull { it.rel == AtomLinkRel.Alternate }?.href,
                        extOpenEntriesInBrowser = feed.extOpenEntriesInBrowser,
                        extShowPreviewImages = feed.extShowPreviewImages,
                    )
                },
            )
            state.platform.shareText(document.toXml())
        }
    }

    // Consume the app-bar "Export OPML" request.
    LaunchedEffect(state.opmlExportRequested) {
        if (state.opmlExportRequested) {
            state.opmlExportRequested = false
            exportOpml()
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val sidePadding = ((maxWidth - ContentWidth) / 2).coerceAtLeast(0.dp)
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = ContentWidth).fillMaxWidth()) {
                    if (busy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }

                    message?.let { MessageBanner(it, messageIsError) }
                }
            }

            if (feeds.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    EmptyFeeds(
                        onAddFeed = { state.addFeedDialogVisible = true },
                        onBrowseCurated = { state.navigate(Screen.CuratedFeeds) },
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f).testTag(TestTags.FEED_LIST),
                    contentPadding = PaddingValues(horizontal = sidePadding),
                ) {
                    itemsIndexed(feeds, key = { _, feed -> feed.id }) { index, feed ->
                        FeedRow(
                            title = feed.title,
                            unread = unread[feed.id] ?: 0,
                            onOpen = {
                                state.navigate(Screen.Entries(EntriesList.BelongToFeed(feed.id)))
                            },
                            onSettings = { state.navigate(Screen.FeedSettings(feed.id)) },
                            onRemove = { removeFeed(feed.id, feed.title) },
                        )
                        if (index != feeds.lastIndex) {
                            HorizontalDivider(Modifier.padding(start = 72.dp))
                        }
                    }
                }
            }
        }
    }

    if (state.addFeedDialogVisible) {
        AddFeedDialog(
            urlState = newFeedField,
            busy = busy,
            error = dialogError,
            onDismiss = { state.addFeedDialogVisible = false },
            onAdd = ::addFeed,
            onBrowseCurated = {
                state.addFeedDialogVisible = false
                state.navigate(Screen.CuratedFeeds)
            },
        )
    }

    if (state.opmlImportDialogVisible) {
        OpmlImportDialog(
            xmlState = opmlField,
            busy = busy,
            error = opmlError,
            onDismiss = { state.opmlImportDialogVisible = false },
            onImport = ::importOpml,
        )
    }
}

@Composable
private fun AddFeedDialog(
    urlState: TextFieldState,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onAdd: () -> Unit,
    onBrowseCurated: () -> Unit,
) {
    val url = urlState.text.toString()
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(Res.string.add_feed)) },
        text = {
            Column {
                Text(
                    text = stringResource(Res.string.add_feed_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                TextButton(
                    enabled = !busy,
                    onClick = onBrowseCurated,
                    contentPadding = PaddingValues(start = 0.dp, end = 12.dp),
                ) {
                    Text(stringResource(Res.string.browse_curated_feeds))
                }
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    state = urlState,
                    label = { Text(stringResource(Res.string.feed_url)) },
                    placeholder = { Text("https://example.com/feed.xml") },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    isError = error != null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    onKeyboardAction = {
                        if (!busy && urlState.text.toString().isNotBlank()) onAdd()
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && url.isNotBlank(), onClick = onAdd) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Text(stringResource(Res.string.add))
                }
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) {
                Text(stringResource(Res.string.cancel))
            }
        },
    )
}

@Composable
internal fun FeedRow(
    title: String,
    unread: Int,
    onOpen: () -> Unit,
    onSettings: () -> Unit,
    onRemove: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    ListItem(
        modifier = Modifier.clickable(onClick = onOpen),
        leadingContent = { FeedBadge(title = title, unread = unread) },
        content = {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        supportingContent = {
            // The plural's own `zero` form is unreachable for English: CLDR gives
            // it no `zero` category, so count 0 resolves to `other` and reads
            // "0 unread entries". Pick the wording explicitly instead.
            Text(
                if (unread == 0) {
                    stringResource(Res.string.no_unread_entries)
                } else {
                    pluralStringResource(Res.plurals.unread_entry_count, unread, unread)
                },
            )
        },
        trailingContent = {
            // Nudge right by 12dp so the icon lines up with the app bar's
            // overflow (the list item keeps 16dp end padding, the bar uses 4dp).
            Box(modifier = Modifier.offset(x = 12.dp)) {
                IconButton(onClick = { menuExpanded = true }) {
                    MaterialSymbol(
                        MaterialSymbols.MoreVert,
                        contentDescription = stringResource(Res.string.feed_options),
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.feed_settings)) },
                        onClick = {
                            menuExpanded = false
                            onSettings()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.remove_feed)) },
                        onClick = {
                            menuExpanded = false
                            onRemove()
                        },
                    )
                }
            }
        },
    )
}

@Composable
private fun FeedBadge(title: String, unread: Int) {
    val container = if (unread > 0) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val content = if (unread > 0) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = CircleShape,
        color = container,
        contentColor = content,
        modifier = Modifier.size(40.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = feedBadgeLabel(title),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

@Composable
private fun EmptyFeeds(
    onAddFeed: () -> Unit,
    onBrowseCurated: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(Res.string.no_feeds_yet), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(Res.string.empty_feeds_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onAddFeed) { Text(stringResource(Res.string.add_feed_by_url)) }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onBrowseCurated) {
            Text(stringResource(Res.string.browse_curated_feeds))
        }
    }
}

@Composable
private fun MessageBanner(message: String, isError: Boolean) {
    val container = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val content = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }

    Surface(
        color = container,
        contentColor = content,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 12.dp),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(12.dp),
        )
    }
}

@Composable
private fun OpmlImportDialog(
    xmlState: TextFieldState,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onImport: () -> Unit,
) {
    val xml = xmlState.text.toString()
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(Res.string.import_opml)) },
        text = {
            Column {
                Text(
                    text = stringResource(Res.string.import_opml_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    state = xmlState,
                    label = { Text(stringResource(Res.string.opml_xml)) },
                    lineLimits = TextFieldLineLimits.MultiLine(4, 8),
                    isError = error != null,
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && xml.isNotBlank(), onClick = onImport) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Text(stringResource(Res.string.import_label))
                }
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) {
                Text(stringResource(Res.string.cancel))
            }
        },
    )
}
