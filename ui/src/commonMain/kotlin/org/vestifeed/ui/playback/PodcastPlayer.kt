package org.vestifeed.ui.playback

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.vestifeed.db.table.LinkTable
import org.vestifeed.platform.proxiedUrl
import org.vestifeed.ui.AppState

/** How often the now-playing bar refreshes its position. */
private const val PositionPollMillis = 500L

/** Polls to wait for playback to start before giving up (~5s). */
private const val StartTimeoutAttempts = 10

/**
 * App-wide podcast playback, owned by [AppState] rather than the Podcasts
 * screen so audio and the now-playing bar survive switching tabs. Preparing a
 * download and polling the host player run in the app's scope, not a screen's,
 * so leaving the Podcasts tab mid-download still starts the episode.
 */
class PodcastPlayer(private val state: AppState) {
    /** Link id of the episode currently playing in the built-in player, or null. */
    var playingLinkId by mutableStateOf<Long?>(null)
        private set

    /** Title of the playing episode, kept here so the bar outlives the list. */
    var playingTitle by mutableStateOf("")
        private set

    /** Link id whose audio is being downloaded, or null when idle. */
    var preparingLinkId by mutableStateOf<Long?>(null)
        private set

    /** Download progress of [preparingLinkId] in `0f..1f`, or null if unknown. */
    var downloadProgress by mutableStateOf<Double?>(null)
        private set

    /** Current playback position in milliseconds. */
    var positionMs by mutableStateOf(0L)
        private set

    /** Duration of the playing episode in milliseconds, or 0 while unknown. */
    var durationMs by mutableStateOf(0L)
        private set

    /** Whether the now-playing bar has enough information to be shown. */
    val isActive: Boolean
        get() = playingLinkId != null && durationMs > 0L

    private var pollJob: Job? = null
    private var prepareJob: Job? = null
    private var prepareToken = 0L

    /**
     * Starts or stops [row]. Tapping the playing episode stops it; tapping
     * another one replaces the current playback (after downloading it, when
     * using the built-in player). External playback is handed off to the host
     * and never enters the now-playing state.
     */
    fun toggle(row: LinkTable.AudioEnclosureRow) {
        if (playingLinkId == row.linkId) {
            stop()
            return
        }
        if (preparingLinkId != null) return

        if (!state.conf.useBuiltInAudioPlayer) {
            if (playingLinkId != null) stop()
            // Hand the enclosure to the host's external player. On desktop that
            // is the system's default media player, so download it first; on
            // Android and the browser it is the browser, opened synchronously so
            // the browser still counts it as a user gesture.
            if (state.platform.supportsExternalAudioPlayer) {
                val token = ++prepareToken
                preparingLinkId = row.linkId
                downloadProgress = row.extEnclosureDownloadProgress
                prepareJob = state.scope.launch {
                    try {
                        state.platform.openAudioExternally(
                            url = proxiedUrl(row.href),
                            useBuiltInBrowser = state.conf.useBuiltInBrowser,
                        ) {
                            if (token == prepareToken) downloadProgress = it
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        // The host reports failures by returning/throwing; the
                        // row simply returns to its idle state.
                    } finally {
                        if (token == prepareToken) {
                            preparingLinkId = null
                            downloadProgress = null
                            prepareJob = null
                        }
                    }
                }
            } else {
                state.platform.openUrl(proxiedUrl(row.href), state.conf.useBuiltInBrowser)
            }
            return
        }

        val token = ++prepareToken
        preparingLinkId = row.linkId
        downloadProgress = row.extEnclosureDownloadProgress
        prepareJob = state.scope.launch {
            try {
                val uri = state.platform.cacheAudio(proxiedUrl(row.href)) {
                    if (token == prepareToken) downloadProgress = it
                }
                if (uri != null && token == prepareToken) {
                    state.withDb { state.db.link.updateEnclosureProgress(row.linkId, null, uri) }
                    if (token != prepareToken) return@launch
                    state.platform.playAudio(uri, row.entryTitle, row.feedTitle)
                    playingLinkId = row.linkId
                    playingTitle = row.entryTitle
                    positionMs = 0L
                    durationMs = runCatching { state.platform.audioDurationMs() }.getOrNull() ?: 0L
                    startPolling(row.linkId)
                }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
                // Download/playback failure leaves the player idle.
            } finally {
                if (token == prepareToken) {
                    preparingLinkId = null
                    downloadProgress = null
                    prepareJob = null
                }
            }
        }
    }

    /** Stops in-app playback and clears the now-playing state. */
    fun stop() {
        prepareToken++
        prepareJob?.cancel()
        prepareJob = null
        preparingLinkId = null
        downloadProgress = null
        pollJob?.cancel()
        pollJob = null
        clearPlayback()
    }

    /** Seeks the in-app player to [position] milliseconds. */
    fun seek(position: Long) {
        state.platform.seekAudio(position)
        positionMs = position
    }

    private fun clearPlayback() {
        state.platform.stopAudio()
        playingLinkId = null
        playingTitle = ""
        positionMs = 0L
        durationMs = 0L
    }

    // Follow the player while something is playing. Position is null until the
    // player is ready, so wait for a first reading before treating null as
    // "finished"; give up if it never starts.
    private fun startPolling(linkId: Long) {
        pollJob?.cancel()
        pollJob = state.scope.launch {
            var started = false
            var attempts = 0
            while (playingLinkId == linkId) {
                val position = state.platform.audioPositionMs()
                val duration = state.platform.audioDurationMs()
                if (position != null) started = true
                val ended = (started && position == null) ||
                    (started && duration != null && duration > 0 && position != null &&
                        position >= duration) ||
                    (!started && attempts >= StartTimeoutAttempts)
                if (ended) {
                    pollJob = null
                    clearPlayback()
                    break
                }
                positionMs = position ?: positionMs
                durationMs = duration ?: durationMs
                attempts++
                delay(PositionPollMillis)
            }
        }
    }
}
