package org.vestifeed.ui.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * Plays podcast enclosures outside the activity, as a foreground service of type
 * `mediaPlayback`. That is what keeps audio running once the screen turns off:
 * without it the process has no foreground importance, so the OS freezes it and
 * playback dies with the activity.
 *
 * The notification (with play/pause, seek and the cover art ExoPlayer exposes)
 * is Media3's default; it is also what makes the service foreground, which in
 * turn is what exempts it from Doze's process freeze.
 */
class VestiPlaybackService : MediaSessionService() {

    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()

        val player = ExoPlayer.Builder(this)
            // `handleAudioFocus = true` requests AUDIOFOCUS_GAIN on play and
            // pauses on a loss (a call, a navigation prompt), instead of playing
            // over whatever else is running.
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .build(),
                true,
            )
            // Pause when headphones are unplugged, rather than blaring the
            // podcast out of the phone's speaker.
            .setHandleAudioBecomingNoisy(true)
            // Hold a partial wake lock while playing, so the CPU is not
            // suspended mid-episode; released when playback stops.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        val builder = MediaSession.Builder(this, player)
        openAppIntent()?.let(builder::setSessionActivity)
        session = builder.build()
    }

    /** Tapping the notification opens the app. */
    private fun openAppIntent(): PendingIntent? =
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(
                this,
                0,
                it,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /**
     * Swiping the app out of recents ends the service, unless audio is actually
     * running: a podcast in progress should survive that, a paused player
     * should not hold a foreground service and a notification.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0 ||
            player.playbackState == Player.STATE_ENDED
        ) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
