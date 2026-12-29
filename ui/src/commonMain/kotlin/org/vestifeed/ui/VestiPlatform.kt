package org.vestifeed.ui

import org.vestifeed.ui.diagnostics.DiskCacheStats
import org.vestifeed.ui.updates.UpdateService

/** The outcome of asking the user to open a Vesti backup file. */
sealed interface BackupFileResult {
    /** The user picked a readable backup; [content] is the SQL script. */
    data class Opened(val content: String) : BackupFileResult

    /** The user dismissed the file picker. */
    data object Cancelled : BackupFileResult

    /** The file could not be read or decompressed. */
    data class Failed(val message: String?) : BackupFileResult
}

/** How a request to save a text file ended. */
enum class SaveFileResult {
    /** The user picked a destination and the file was written. */
    Saved,

    /** The user dismissed the destination picker. */
    Cancelled,

    /** The save could not be completed (or this host has no file picker). */
    Failed,
}

/**
 * The platform services the shared Compose UI needs from its host. Android
 * implements these with a Custom Tab / share intent; the browser target opens
 * a new tab / uses the Web Share API.
 */
interface VestiPlatform {
    /**
     * The host's self-update channel, or null when the host cannot replace its
     * own package (the browser), or is not running from one it can replace (a
     * development build, the .deb package) so the update check is hidden.
     */
    val updates: UpdateService? get() = null

    /**
     * Closes the app once an update replaced the package it runs from, so the
     * replacement starts in its place. Only hosts whose [updates] reports
     * [org.vestifeed.ui.updates.UpdateInstallResult.RestartRequired] call this;
     * the others never do.
     */
    fun restartForUpdate() {}

    /**
     * Whether the host supports the touch pull-to-refresh gesture on the entry
     * lists. True on Android; the desktop window and the browser have no touch
     * pull, so they turn the gesture off and refresh from the app bar or the
     * entry swipe actions instead.
     */
    val supportsPullToRefresh: Boolean get() = true

    /**
     * Whether the host can sync periodically on its own while the app is not in
     * the foreground. False on desktop, which has no background scheduler, so
     * the "Sync in background" setting is shown disabled there. Hosts that
     * never sync in the background simply leave the setting at its default.
     */
    val supportsBackgroundSync: Boolean get() = true

    /**
     * Tells the host whether periodic background sync is on, and how often it
     * should run. A host with a scheduler (Android) installs or removes its
     * periodic work; the others ignore it, and [supportsBackgroundSync] false
     * is passed through as [enabled] = false so nothing is ever scheduled
     * where it cannot run. Called once the configuration is loaded and again
     * whenever the related settings change.
     */
    fun applyBackgroundSync(enabled: Boolean, intervalMillis: Long) {}

    /**
     * Whether the host has an in-app browser to open links in (Android's
     * Custom Tab). False on desktop and the browser, whose [openUrl] always
     * hands links to the system browser / a new tab and ignores the flag, so
     * the "Use built-in browser" setting is shown disabled there.
     */
    val supportsBuiltInBrowser: Boolean get() = false

    /**
     * Whether the host favours a physical keyboard, e.g. a desktop window. When
     * true the sign-in form focuses its first field so typing can begin without
     * a click; touch hosts leave it unfocused so no soft keyboard pops up.
     */
    val supportsHardwareKeyboard: Boolean get() = false

    /**
     * Whether the host can call the full-text fetch service itself. True where
     * the app makes its own HTTPS requests; the browser would call the service
     * from a foreign origin, which CORS blocks, so there it hides the action.
     */
    val supportsFullTextFetch: Boolean get() = true

    /**
     * Opens [url] in a browser. When [useBuiltInBrowser] is true the host uses
     * its in-app browser (an Android Custom Tab); otherwise it hands the link to
     * the system browser. Hosts without an in-app browser ignore the flag.
     */
    fun openUrl(url: String, useBuiltInBrowser: Boolean)

    /** Shares [text] through the platform share sheet. */
    fun shareText(text: String)

    /**
     * Gzips [content] and asks the user where to save it as [fileName].
     * Android uses the Storage Access Framework document picker, desktop a
     * save dialog, and the browser a download. The caller supplies a `.gz`
     * file name; hosts that cannot compress fall back to the plain file name.
     */
    suspend fun saveGzippedTextFile(fileName: String, content: String): SaveFileResult = SaveFileResult.Failed

    /**
     * Asks the user to pick a Vesti backup file (`.sql` or gzipped `.sql.gz`)
     * and returns its SQL script. The picker opens without leaving the app's
     * current screen; Android uses the Storage Access Framework, desktop a
     * file chooser and the browser a file input element.
     */
    suspend fun openBackupFile(): BackupFileResult = BackupFileResult.Failed(null)

    /**
     * The directory Coil keeps its disk cache in, or null when the host has no
     * filesystem cache (the browser). Hosts that return a path create the
     * directory before returning it: Coil measures free space when the loader
     * is built and a missing directory silently lowers its cache limit.
     */
    val imageCacheDirectory: String? get() = null

    /**
     * Reads the audio enclosure cache owned by [cacheAudio]. Null on hosts that
     * do not keep a filesystem audio cache (the browser streams directly).
     */
    suspend fun audioCacheStats(): DiskCacheStats? = null

    /**
     * Makes the audio enclosure at [url] available for playback, downloading it
     * first if needed and reporting [onProgress] in `0f..1f` (or null when the
     * size is unknown). Returns a URI for [playAudio], or null on failure.
     * Hosts without a filesystem may simply return [url] for streaming.
     */
    suspend fun cacheAudio(url: String, onProgress: (Double?) -> Unit): String?

    /**
     * Plays [uri] (from [cacheAudio]) with the host's built-in player. [title]
     * and [subtitle] are shown wherever the host has somewhere to show them —
     * on Android, the media notification and the lock screen.
     */
    fun playAudio(uri: String, title: String, subtitle: String)

    /**
     * Whether the host can hand an audio enclosure to the platform's default
     * media player, rather than only a browser. True on desktop; false on
     * Android and the browser, where disabling the built-in player falls back to
     * opening the stream in the browser.
     */
    val supportsExternalAudioPlayer: Boolean get() = false

    /**
     * Opens the audio enclosure at [url] outside the app, used when the built-in
     * player is disabled. Hosts with a default media player download the file and
     * hand it over, reporting [onProgress] in `0f..1f` (or null when the size is
     * unknown); the default implementation opens [url] in the browser (the in-app
     * one when [useBuiltInBrowser] is set), streaming it. Called from a coroutine
     * only when [supportsExternalAudioPlayer] is true.
     */
    suspend fun openAudioExternally(
        url: String,
        useBuiltInBrowser: Boolean,
        onProgress: (Double?) -> Unit,
    ) {
        openUrl(url, useBuiltInBrowser)
    }

    /** Stops any in-app playback started by [playAudio]. */
    fun stopAudio()

    /** Current in-app playback position in ms, or null when nothing is playing. */
    fun audioPositionMs(): Long?

    /** In-app playback duration in ms, or null while it is still unknown. */
    fun audioDurationMs(): Long?

    /** Seeks the in-app player to [positionMs]. No-op where playback is external. */
    fun seekAudio(positionMs: Long)
}
