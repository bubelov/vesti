package org.vestifeed.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.vestifeed.db.table.TagTable
import org.vestifeed.ui.AppState
import org.vestifeed.ui.EntriesList
import org.vestifeed.ui.Screen
import org.vestifeed.ui.icons.MaterialSymbol
import org.vestifeed.ui.icons.MaterialSymbols
import org.vestifeed.ui.resources.Res
import org.vestifeed.ui.resources.you_have_no_tags

/** The reading width of the screen's content, centered on wide (desktop) windows. */
private val ContentWidth = 720.dp

/**
 * The Tags tab: every tag the backend reports, ordered by name. Tapping one
 * opens the usual entries list filtered to that tag.
 */
@Composable
fun TagsScreen(state: AppState) {
    var tags by remember { mutableStateOf<List<TagTable.Tag>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var refreshKey by remember { mutableStateOf(0) }
    var wasRunning by remember { mutableStateOf(false) }
    val running by state.sync.running.collectAsState()

    LaunchedEffect(running) {
        if (wasRunning && !running) refreshKey++
        wasRunning = running
    }

    LaunchedEffect(refreshKey) {
        tags = state.withDb { state.db.tag.selectAll() }
        loading = false
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val sidePadding = ((maxWidth - ContentWidth) / 2).coerceAtLeast(0.dp)
        Box(Modifier.fillMaxSize()) {
            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }

                tags.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(Res.string.you_have_no_tags),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = sidePadding),
                ) {
                    items(tags, key = { it.id }) { tag ->
                        ListItem(
                            modifier = Modifier.clickable {
                                state.navigate(Screen.Entries(EntriesList.BelongToTag(tag.id)))
                            },
                            leadingContent = {
                                MaterialSymbol(
                                    glyph = MaterialSymbols.Label,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            content = { Text(tag.name) },
                        )
                        HorizontalDivider(Modifier.padding(start = 56.dp))
                    }
                }
            }
        }
    }
}
