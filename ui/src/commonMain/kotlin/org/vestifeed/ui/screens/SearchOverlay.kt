@file:OptIn(ExperimentalMaterial3Api::class)

package org.vestifeed.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExpandedFullScreenSearchBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSearchBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import org.jetbrains.compose.resources.stringResource
import org.vestifeed.ui.AppState
import org.vestifeed.ui.TestTags
import org.vestifeed.ui.entries.EntryRow
import org.vestifeed.ui.entries.entrySubtitle
import org.vestifeed.ui.entries.toRow
import org.vestifeed.ui.icons.MaterialSymbol
import org.vestifeed.ui.icons.MaterialSymbols
import org.vestifeed.ui.resources.Res
import org.vestifeed.ui.resources.back
import org.vestifeed.ui.resources.clear_search
import org.vestifeed.ui.resources.no_results
import org.vestifeed.ui.resources.search
import org.vestifeed.ui.resources.type_at_least_3_characters_to_search

/** Coalesce keystrokes before running the (full-table) search query. */
private const val SearchDebounceMillis = 300L

/** A shorter query would match most of the table, so it waits for more input. */
private const val MinSearchQueryLength = 3

/** Keep result text on a comfortable measure on wide (desktop) windows. */
private val SearchResultsWidth = 760.dp

/**
 * The Material 3 full-screen search view.
 *
 * It opens expanded, so the search field takes over the top of the screen with
 * the keyboard focused, and the results fill the space below it. The view is a
 * dialog layer: the system back gesture, Escape and the leading back arrow all
 * close it, and keys typed into the field never reach the entry-list shortcuts
 * behind it.
 */
@Composable
internal fun SearchOverlay(
    state: AppState,
    onDismiss: () -> Unit,
    onOpenEntry: (String) -> Unit,
) {
    val searchBarState = rememberSearchBarState(initialValue = SearchBarValue.Expanded)
    val textFieldState = rememberTextFieldState()
    val query by remember { derivedStateOf { textFieldState.text.toString() } }
    val trimmedQuery = query.trim()

    var rows by remember { mutableStateOf<List<EntryRow>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }

    val keyboard = LocalSoftwareKeyboardController.current
    val inputFocus = remember { FocusRequester() }

    // The dialog's back/Escape handling asks the search bar to collapse. There
    // is no collapsed bar to shrink back into here (the app bar's icon opens
    // the view), so the overlay is removed as soon as the collapse is
    // requested and the dialog layer plays its own exit transition instead.
    LaunchedEffect(searchBarState) {
        snapshotFlow { searchBarState.targetValue }
            .collect { value ->
                if (value == SearchBarValue.Collapsed) onDismiss()
            }
    }

    // The effect restarts on every keystroke and its debounce delay is
    // cancelled, so a fast typist's input turns into one query.
    LaunchedEffect(textFieldState, state.conf) {
        snapshotFlow { textFieldState.text.toString().trim() }
            .collectLatest { trimmed ->
                if (trimmed.length < MinSearchQueryLength) {
                    rows = emptyList()
                    loading = false
                } else {
                    loading = true
                    delay(SearchDebounceMillis)
                    rows = state.withDb {
                        state.db.entry.selectByQuery(trimmed).map { it.toRow(state.conf) }
                    }
                    loading = false
                }
            }
    }

    ExpandedFullScreenSearchBar(
        state = searchBarState,
        modifier = Modifier.testTag(TestTags.SEARCH_OVERLAY),
        inputField = {
            SearchBarDefaults.InputField(
                textFieldState = textFieldState,
                searchBarState = searchBarState,
                // A live query already shows results; the IME action only puts
                // the keyboard away. Focus stays in the field, so a hardware
                // keyboard can keep refining the query.
                onSearch = { keyboard?.hide() },
                modifier = Modifier.focusRequester(inputFocus).testTag(TestTags.SEARCH_FIELD),
                placeholder = {
                    Text(
                        text = stringResource(Res.string.search),
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                },
                leadingIcon = {
                    IconButton(onClick = onDismiss) {
                        MaterialSymbol(
                            MaterialSymbols.ArrowBack,
                            contentDescription = stringResource(Res.string.back),
                        )
                    }
                },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(
                            onClick = {
                                textFieldState.setTextAndPlaceCursorAtEnd("")
                                inputFocus.requestFocus()
                            },
                        ) {
                            MaterialSymbol(
                                MaterialSymbols.Close,
                                contentDescription = stringResource(Res.string.clear_search),
                            )
                        }
                    }
                } else {
                    null
                },
            )
        },
    ) {
        SearchResults(
            trimmedQuery = trimmedQuery,
            loading = loading,
            rows = rows,
            showAuthor = state.conf.showAuthorName,
            language = state.conf.language,
            // The entry opens underneath the closing dialog, so the reader
            // never sees a bare list between the two.
            onOpenEntry = { row ->
                onOpenEntry(row.id)
                onDismiss()
            },
        )
    }
}

@Composable
private fun SearchResults(
    trimmedQuery: String,
    loading: Boolean,
    rows: List<EntryRow>,
    showAuthor: Boolean,
    language: String?,
    onOpenEntry: (EntryRow) -> Unit,
) {
    when {
        trimmedQuery.length < MinSearchQueryLength -> SearchMessage(
            stringResource(Res.string.type_at_least_3_characters_to_search),
        )

        rows.isEmpty() && loading -> Box(
            Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator()
        }

        rows.isEmpty() -> SearchMessage(stringResource(Res.string.no_results))

        else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .widthIn(max = SearchResultsWidth)
                    .fillMaxWidth()
                    .fillMaxHeight(),
            ) {
                // Keep the previous results visible while the next query runs, with
                // a thin indicator rather than replacing the list with a spinner.
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth().testTag(TestTags.SEARCH_RESULTS),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(rows, key = { it.id }) { row ->
                        SearchResult(
                            row = row,
                            subtitle = entrySubtitle(
                                row = row,
                                showAuthor = showAuthor,
                                language = language,
                            ),
                            onClick = { onOpenEntry(row) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchMessage(text: String) {
    Box(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SearchResult(
    row: EntryRow,
    subtitle: String,
    onClick: () -> Unit,
) {
    // Strip first: an image-only or empty HTML summary is non-blank as markup
    // but has no text, and showing it would reserve an invisible line.
    val preview = if (row.showPreviewText) stripHtml(row.summary) else ""

    OutlinedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().testTag(TestTags.searchResult(row.id)),
    ) {
        Column(Modifier.padding(16.dp)) {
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
            if (preview.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
