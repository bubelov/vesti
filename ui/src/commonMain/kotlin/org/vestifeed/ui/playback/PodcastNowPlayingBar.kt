package org.vestifeed.ui.playback

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import org.vestifeed.ui.AppState
import org.vestifeed.ui.icons.MaterialSymbol
import org.vestifeed.ui.icons.MaterialSymbols
import org.vestifeed.ui.resources.Res
import org.vestifeed.ui.resources.stop

/**
 * The app-wide now-playing widget. It used to live inside the Podcasts screen
 * and stopped playback when that screen was disposed; it now renders in the
 * scaffold's bottom bar whenever [PodcastPlayer] has an active episode, so the
 * reader can keep listening while browsing other tabs.
 *
 * [padNavigationBars] adds the system navigation-bar inset when there is no
 * bottom navigation bar underneath (pushed screens).
 */
@Composable
fun PodcastNowPlayingBar(
    state: AppState,
    padNavigationBars: Boolean,
    modifier: Modifier = Modifier,
) {
    val player = state.podcastPlayer
    if (!player.isActive) return

    // While dragging, follow the thumb; otherwise follow the player.
    var dragValue by remember(player.playingLinkId) { mutableStateOf<Float?>(null) }
    val max = player.durationMs.coerceAtLeast(1L).toFloat()

    Surface(tonalElevation = 3.dp, modifier = modifier) {
        Column(
            Modifier
                .fillMaxWidth()
                .then(if (padNavigationBars) Modifier.navigationBarsPadding() else Modifier)
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
        ) {
            Text(
                text = player.playingTitle,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { player.stop() }) {
                    MaterialSymbol(MaterialSymbols.Stop, contentDescription = stringResource(Res.string.stop))
                }
                Text(
                    text = formatDuration(dragValue?.toLong() ?: player.positionMs),
                    style = MaterialTheme.typography.labelSmall,
                )
                val position = (dragValue ?: player.positionMs.toFloat()).coerceIn(0f, max)
                // Recreated when the duration changes, as the old value-based
                // Slider was: its state owns the range it snaps within.
                val sliderState = remember(max) {
                    SliderState(value = position, trackRange = 0f..max)
                }
                sliderState.value = position
                Slider(
                    state = sliderState,
                    onValueChange = { dragValue = it },
                    onValueChangeFinished = {
                        dragValue?.let { player.seek(it.toLong()) }
                        dragValue = null
                    },
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
                Text(
                    text = formatDuration(player.durationMs),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

/** `m:ss` for a millisecond duration. */
private fun formatDuration(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    return "${totalSeconds / 60}:${(totalSeconds % 60).toString().padStart(2, '0')}"
}
