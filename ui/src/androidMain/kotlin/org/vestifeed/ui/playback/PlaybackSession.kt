package org.vestifeed.ui.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture

/**
 * The UI's handle on [VestiPlaybackService]: one [MediaController] per process,
 * connected on first use and reused afterwards. The controller is what makes
 * playback outlive the activity — the player itself lives in the service, which
 * the OS keeps foreground and awake while it is playing.
 *
 * Every call has to happen on the main thread (a MediaController requirement);
 * the mutating ones hop there themselves, the reads answer `null` off it, since
 * position polling comes from the composition anyway.
 */
internal object PlaybackSession {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var controller: MediaController? = null

    /** The connection being opened, if the service is not attached yet. */
    private var connecting: ListenableFuture<MediaController>? = null

    /**
     * Bumped by every play/stop command. A connection that finishes after a
     * later stop must not start the superseded track.
     */
    private var playToken = 0L

    /** Plays [uri], replacing whatever was playing. */
    fun play(context: Context, uri: Uri, title: String, subtitle: String) = onMain {
        val token = ++playToken
        withController(context.applicationContext) { controller ->
            if (token == playToken) controller.start(uri, title, subtitle)
        }
    }

    /** Stops playback and drops the item, so the service can leave foreground. */
    fun stop() = onMain {
        playToken++
        val player = controller?.takeIf { it.isConnected } ?: return@onMain
        player.stop()
        player.clearMediaItems()
    }

    fun positionMs(): Long? = readOnMain {
        val player = controller?.takeIf { it.isConnected } ?: return@readOnMain null
        if (player.mediaItemCount == 0 || player.playbackState == Player.STATE_IDLE) {
            null
        } else {
            player.currentPosition
        }
    }

    fun durationMs(): Long? = readOnMain {
        val player = controller?.takeIf { it.isConnected } ?: return@readOnMain null
        player.duration.takeIf { it > 0 }
    }

    fun seek(positionMs: Long) = onMain {
        controller?.takeIf { it.isConnected }?.seekTo(positionMs)
    }

    /**
     * Runs [block] with a connected controller, opening the connection first if
     * this is the first playback of the process. Concurrent callers share one
     * connection: a second tap must not leave a second controller bound to the
     * service forever.
     */
    private fun withController(context: Context, block: (MediaController) -> Unit) {
        controller?.takeIf { it.isConnected }?.let {
            block(it)
            return
        }

        val future = connecting ?: MediaController.Builder(
            context,
            SessionToken(context, ComponentName(context, VestiPlaybackService::class.java)),
        ).buildAsync().also { connecting = it }

        future.addListener({
            connecting = null
            val connected = runCatching { future.get() }.getOrNull() ?: return@addListener
            controller = connected
            block(connected)
        }, ContextCompat.getMainExecutor(context))
    }

    /**
     * The metadata is what the notification and the lock screen show; without
     * it they fall back to the cache file's hash for a name.
     */
    private fun MediaController.start(uri: Uri, title: String, subtitle: String) {
        val item = MediaItem.Builder()
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title.ifBlank { null })
                    .setArtist(subtitle.ifBlank { null })
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .build(),
            )
            .build()
        setMediaItem(item)
        prepare()
        play()
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private fun <T> readOnMain(block: () -> T?): T? =
        if (Looper.myLooper() == Looper.getMainLooper()) block() else null
}
