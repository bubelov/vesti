package org.vestifeed.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.vestifeed.db.table.LinkTable
import org.vestifeed.ui.AppState
import org.vestifeed.ui.Screen
import org.vestifeed.ui.i18n.formatLocalizedDate
import org.vestifeed.ui.icons.MaterialSymbol
import org.vestifeed.ui.icons.MaterialSymbols
import org.vestifeed.ui.resources.Res
import org.vestifeed.ui.resources.play
import org.vestifeed.ui.resources.stop
import org.vestifeed.ui.resources.you_have_no_podcasts

/** The reading width of the screen's content, centered on wide (desktop) windows. */
private val ContentWidth = 720.dp

/**
 * The Podcasts tab: every audio enclosure across the feeds, newest first. The
 * play button downloads the episode (when needed) and plays it in-app — or,
 * when the built-in player is disabled, hands it to the system's default media
 * player (or the browser where the host has none). Playback lives in
 * [AppState.podcastPlayer], so it continues — with the now-playing bar in the
 * scaffold — while the reader browses other tabs. Tapping a row opens the entry.
 */
@Composable
fun PodcastsScreen(state: AppState) {
    val player = state.podcastPlayer
    var rows by remember { mutableStateOf<List<LinkTable.AudioEnclosureRow>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var refreshKey by remember { mutableStateOf(0) }
    var wasRunning by remember { mutableStateOf(false) }
    val running by state.sync.running.collectAsState()

    LaunchedEffect(running) {
        if (wasRunning && !running) refreshKey++
        wasRunning = running
    }

    LaunchedEffect(refreshKey) {
        rows = state.withDb { state.db.link.selectAudioEnclosureRows() }
        loading = false
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val sidePadding = ((maxWidth - ContentWidth) / 2).coerceAtLeast(0.dp)
        Box(Modifier.fillMaxSize()) {
            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }

                rows.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(Res.string.you_have_no_podcasts),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = sidePadding),
                ) {
                    items(rows, key = { it.linkId }) { row ->
                        ListItem(
                            modifier = Modifier.clickable {
                                state.navigate(Screen.EntryDetail(row.entryId))
                            },
                            // Keep the leading and play icons centred when a
                            // long title wraps: ListItem's default alignment
                            // switches to top once the row grows past one line.
                            verticalAlignment = Alignment.CenterVertically,
                            leadingContent = {
                                MaterialSymbol(
                                    glyph = MaterialSymbols.Podcasts,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            content = {
                                Text(row.entryTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            },
                            supportingContent = {
                                Text("${row.feedTitle} · ${formatLocalizedDate(row.entryPublished, state.conf.language)}")
                            },
                            trailingContent = {
                                when {
                                    player.preparingLinkId == row.linkId -> {
                                        val value = player.downloadProgress
                                        // Keep the spinner in the same 48.dp
                                        // footprint as the IconButton it
                                        // replaces so the row doesn't shift.
                                        Box(
                                            modifier = Modifier.size(48.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            if (value != null) {
                                                CircularProgressIndicator(
                                                    progress = { value.toFloat() },
                                                    modifier = Modifier.size(24.dp),
                                                    strokeWidth = 2.dp,
                                                )
                                            } else {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(24.dp),
                                                    strokeWidth = 2.dp,
                                                )
                                            }
                                        }
                                    }

                                    player.playingLinkId == row.linkId -> IconButton(
                                        onClick = { player.toggle(row) },
                                    ) {
                                        MaterialSymbol(
                                            glyph = MaterialSymbols.Stop,
                                            contentDescription = stringResource(Res.string.stop),
                                        )
                                    }

                                    else -> IconButton(onClick = { player.toggle(row) }) {
                                        MaterialSymbol(
                                            glyph = MaterialSymbols.PlayArrow,
                                            contentDescription = stringResource(Res.string.play),
                                        )
                                    }
                                }
                            },
                        )
                        HorizontalDivider(Modifier.padding(start = 56.dp))
                    }
                }
            }
        }
    }
}
