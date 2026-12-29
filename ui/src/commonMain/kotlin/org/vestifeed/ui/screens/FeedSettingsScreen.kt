@file:OptIn(ExperimentalMaterial3Api::class)

package org.vestifeed.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import org.vestifeed.backend.backend
import org.vestifeed.db.table.FeedTable
import org.vestifeed.feedsettings.exportFeedSettings
import org.vestifeed.parser.AtomLinkRel
import org.vestifeed.ui.AppState
import org.vestifeed.ui.icons.MaterialSymbol
import org.vestifeed.ui.icons.MaterialSymbols
import org.vestifeed.ui.resources.Res
import org.vestifeed.ui.resources.delete_feed
import org.vestifeed.ui.resources.export_settings
import org.vestifeed.ui.resources.feed_url
import org.vestifeed.ui.resources.follow_global
import org.vestifeed.ui.resources.hide
import org.vestifeed.ui.resources.open_entries_in_browser
import org.vestifeed.ui.resources.preview_images
import org.vestifeed.ui.resources.save
import org.vestifeed.ui.resources.saved
import org.vestifeed.ui.resources.show
import org.vestifeed.ui.resources.title

/** The form's width, centered on wide (desktop) windows like the other screens. */
private val ContentWidth = 720.dp

@Composable
fun FeedSettingsScreen(state: AppState, feedId: String) {
    val scope = rememberCoroutineScope()
    var feed by remember { mutableStateOf<FeedTable.Feed?>(null) }
    val titleField = remember { TextFieldState("") }
    val urlField = remember { TextFieldState("") }
    var showImages by remember { mutableStateOf<Boolean?>(null) }
    var openInBrowser by remember { mutableStateOf<Boolean?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(false) }

    LaunchedEffect(feedId) {
        val loadedFeed = state.withDb { state.db.feed.selectById(feedId) }
        feed = loadedFeed
        titleField.setTextAndPlaceCursorAtEnd(loadedFeed?.title ?: "")
        // The subscribed document's address is the feed's `self` link; a local
        // feed is keyed by that URL, a Miniflux one by its server id.
        urlField.setTextAndPlaceCursorAtEnd(
            state.withDb {
                state.db.link.selectByFeedId(feedId).firstOrNull { it.rel == AtomLinkRel.Self }?.href
            } ?: loadedFeed?.id ?: "",
        )
        showImages = loadedFeed?.extShowPreviewImages
        openInBrowser = loadedFeed?.extOpenEntriesInBrowser
        loaded = true
    }

    if (!loaded) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val sidePadding = ((maxWidth - ContentWidth) / 2).coerceAtLeast(0.dp)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = sidePadding)
                .padding(16.dp),
        ) {
            OutlinedTextField(
                // Disabled, not read-only: the address is the feed's identity,
                // and a read-only field renders exactly like the editable title
                // field below it.
                state = urlField,
                enabled = false,
                label = { Text(stringResource(Res.string.feed_url)) },
                lineLimits = TextFieldLineLimits.SingleLine,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                state = titleField,
                label = { Text(stringResource(Res.string.title)) },
                lineLimits = TextFieldLineLimits.SingleLine,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(20.dp))
            Text(stringResource(Res.string.preview_images), style = MaterialTheme.typography.titleMedium)
            PreviewOption(stringResource(Res.string.follow_global), showImages == null) { showImages = null }
            PreviewOption(stringResource(Res.string.show), showImages == true) { showImages = true }
            PreviewOption(stringResource(Res.string.hide), showImages == false) { showImages = false }

            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(Res.string.open_entries_in_browser),
                    modifier = Modifier.weight(1f),
                )
                Switch(checked = openInBrowser == true, onCheckedChange = { openInBrowser = it })
            }

            Spacer(Modifier.height(24.dp))
            Button(
                onClick = {
                    scope.launch {
                        val current = feed ?: return@launch
                        val title = titleField.text.toString()
                        val updated = current.copy(
                            title = title,
                            extShowPreviewImages = showImages,
                            extOpenEntriesInBrowser = openInBrowser,
                        )
                        state.withDb {
                            state.db.feed.insertOrReplace(updated)
                            try {
                                backend(state.db, state.userAgent).updateFeedTitle(feedId, title)
                            } catch (c: kotlinx.coroutines.CancellationException) {
                                throw c
                            } catch (t: Throwable) {
                                println("vesti: could not rename the feed on the server: $t")
                            }
                        }
                        feed = updated
                        message = getString(Res.string.saved)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                MaterialSymbol(MaterialSymbols.Save, contentDescription = null, size = 18.sp)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(Res.string.save))
            }

            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    scope.launch {
                        val current = feed ?: return@launch
                        val json = exportFeedSettings(listOf(current), state.conf.backend)
                        state.platform.shareText(json)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                MaterialSymbol(MaterialSymbols.Download, contentDescription = null, size = 18.sp)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(Res.string.export_settings))
            }

            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    scope.launch {
                        state.deleteFeed(feedId)
                        state.pop()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                MaterialSymbol(MaterialSymbols.Delete, contentDescription = null, size = 18.sp)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(Res.string.delete_feed))
            }

            message?.let {
                Spacer(Modifier.height(12.dp))
                Text(it)
            }
        }
    }
}

@Composable
private fun PreviewOption(
    label: String,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Text(label)
    }
}
