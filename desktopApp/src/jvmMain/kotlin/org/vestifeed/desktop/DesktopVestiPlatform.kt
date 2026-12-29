package org.vestifeed.desktop

import io.github.kdroidfilter.composemediaplayer.audio.AudioPlayer
import io.github.kdroidfilter.composemediaplayer.audio.isPlaying
import java.awt.Component
import java.awt.Container
import java.awt.Desktop
import java.awt.Dimension
import java.awt.Toolkit
import java.awt.Window
import java.awt.datatransfer.StringSelection
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.swing.JFileChooser
import javax.swing.JList
import javax.swing.JTable
import javax.swing.SwingUtilities
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.system.exitProcess
import org.vestifeed.desktop.update.DesktopUpdateService
import org.vestifeed.ui.BackupFileResult
import org.vestifeed.ui.SaveFileResult
import org.vestifeed.ui.VestiPlatform
import org.vestifeed.ui.diagnostics.DiskCacheStats
import org.vestifeed.ui.updates.UpdateService

/**
 * Desktop implementation of the shared UI's platform services. Opening a link
 * hands it to the system browser; sharing copies the text to the clipboard,
 * since desktop has no share sheet (the same fallback the browser target uses).
 * Audio enclosures are played in-process with rodio, so the shared player UI
 * (position, duration, scrubber) behaves as it does on Android.
 */
class DesktopVestiPlatform(
    /**
     * The scale Compose renders the app at (the Wayland compositor's scale on
     * a fractional-scaled Linux session, where AWT stays at 1x). Swing dialog
     * content has to be scaled by the same factor to match the app.
     */
    private val uiScale: Float = 1f,
) : VestiPlatform {

    /**
     * The AppImage's self-update channel, or null outside an AppImage: a
     * development run or the .deb package has no single file to replace, so the
     * update check stays hidden.
     */
    override val updates: UpdateService? = DesktopUpdateService.forCurrentBuild()

    /**
     * Ends the application, set when the window opens. An installed update has
     * already spawned its replacement, which is waiting for this process to
     * exit.
     */
    @Volatile
    var exitForUpdate: (() -> Unit)? = null

    override fun restartForUpdate() {
        val quit = exitForUpdate
        if (quit != null) quit() else exitProcess(0)
    }

    // Desktop has no touch pull gesture.
    override val supportsPullToRefresh: Boolean = false

    // Desktop has no background scheduler, so periodic background sync is not
    // possible; the setting is shown disabled.
    override val supportsBackgroundSync: Boolean = false

    // Desktop is keyboard-first: the sign-in form focuses its first field and
    // submits on Enter.
    override val supportsHardwareKeyboard: Boolean = true

    // Disabling the built-in player routes podcasts to the system's default
    // media player rather than the browser.
    override val supportsExternalAudioPlayer: Boolean = true

    // Desktop has no in-app browser, so the flag is ignored and links always go
    // to the system browser.
    override fun openUrl(url: String, useBuiltInBrowser: Boolean) {
        val opened = runCatching {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().browse(URI(url))
                true
            } else {
                false
            }
        }.onFailure { println("vesti: could not open $url: $it") }.getOrDefault(false)
        // Wayland hands the focus to the launcher, not the browser (see
        // BrowserWindow.kt), so bring the browser's window forward.
        if (opened) raiseBrowserWindow()
    }

    override fun shareText(text: String) {
        runCatching {
            val selection = StringSelection(text)
            Toolkit.getDefaultToolkit().systemClipboard.setContents(selection, selection)
        }.onFailure { println("vesti: could not copy to the clipboard: $it") }
    }

    override suspend fun saveGzippedTextFile(fileName: String, content: String): SaveFileResult {
        val chosen = suspendCancellableCoroutine<File?> { continuation ->
            val choose = {
                val dialog = newFileChooser("Export database")
                dialog.selectedFile = File(fileName)
                dialog.scaleSwingContent(uiScale)
                val approved = dialog.showSaveDialog(activeWindow()) == JFileChooser.APPROVE_OPTION
                val file = if (approved) dialog.selectedFile else null
                if (continuation.isActive) continuation.resume(file)
            }
            // Always defer to the event loop, even when already on the EDT:
            // the Compose coroutine dispatcher runs on the EDT, and showing a
            // modal dialog inside the coroutine's call stack lets the dialog's
            // nested event loop re-enter Compose's dispatcher while the
            // coroutine machinery is mid-flight.
            SwingUtilities.invokeLater(choose)
        } ?: return SaveFileResult.Cancelled

        return withContext(Dispatchers.IO) {
            try {
                FileOutputStream(chosen).use { out ->
                    GZIPOutputStream(out).use { gzip ->
                        gzip.write(content.toByteArray(Charsets.UTF_8))
                    }
                }
                SaveFileResult.Saved
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                println("vesti: could not save $fileName: $t")
                SaveFileResult.Failed
            }
        }
    }

    override suspend fun openBackupFile(): BackupFileResult {
        val chosen = suspendCancellableCoroutine<File?> { continuation ->
            val choose = {
                val dialog = newFileChooser("Restore from backup")
                dialog.fileSelectionMode = JFileChooser.FILES_ONLY
                dialog.scaleSwingContent(uiScale)
                val approved = dialog.showOpenDialog(activeWindow()) == JFileChooser.APPROVE_OPTION
                val file = if (approved) dialog.selectedFile else null
                if (continuation.isActive) continuation.resume(file)
            }
            // See saveGzippedTextFile: never run a modal dialog inline on the
            // coroutine's EDT stack.
            SwingUtilities.invokeLater(choose)
        } ?: return BackupFileResult.Cancelled

        return withContext(Dispatchers.IO) {
            try {
                val raw = chosen.readBytes()
                val bytes = if (raw.size >= 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()) {
                    GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() }
                } else {
                    raw
                }
                BackupFileResult.Opened(bytes.toString(Charsets.UTF_8))
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                println("vesti: could not read backup file: $t")
                BackupFileResult.Failed(t.message)
            }
        }
    }

    override val imageCacheDirectory: String?
        get() = imageCacheDirectoryFile().absolutePath

    override suspend fun audioCacheStats(): DiskCacheStats? = withContext(Dispatchers.IO) {
        directoryStats(audioCacheDirectory())
    }

    override suspend fun cacheAudio(url: String, onProgress: (Double?) -> Unit): String? =
        withContext(Dispatchers.IO) {
            // Per-user cache under the platform cache directory, not a
            // predictable shared /tmp directory another local user could
            // pre-populate or symlink.
            val dir = audioCacheDirectory().apply { mkdirs() }
            downloadToFile(url, File(dir, audioFileName(url)), onProgress)
        }

    // A single in-app player, created lazily on first playback so constructing
    // the platform never touches an audio device. Rodio keeps the output device
    // open across tracks, so the same instance is reused.
    private var audioPlayer: AudioPlayer? = null

    private fun ensureAudioPlayer(): AudioPlayer? =
        audioPlayer ?: runCatching { AudioPlayer() }
            .onSuccess { audioPlayer = it }
            .getOrNull()

    // Plays the downloaded enclosure in-process, so the shared player UI
    // (position, duration, scrubber) works as it does on Android.
    override fun playAudio(uri: String, title: String, subtitle: String) {
        runCatching { ensureAudioPlayer()?.play(uri) }
            .onFailure { println("vesti: could not play $uri: $it") }
    }

    // With the built-in player disabled, download the enclosure and hand the
    // file to the system's default media player — the behaviour desktop had
    // before the in-app player existed.
    override suspend fun openAudioExternally(
        url: String,
        useBuiltInBrowser: Boolean,
        onProgress: (Double?) -> Unit,
    ) {
        val uri = cacheAudio(url, onProgress) ?: return
        runCatching {
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(File(uri))
            }
        }.onFailure { println("vesti: could not open $uri: $it") }
    }

    override fun stopAudio() {
        runCatching { audioPlayer?.stop() }
            .onFailure { println("vesti: could not stop the audio player: $it") }
    }

    // Once Rodio finishes a track it parks just short of the duration and
    // reports IDLE rather than null; the shared UI treats a null position as
    // "finished" (as Android does), so map the idle state to null here.
    override fun audioPositionMs(): Long? {
        val player = audioPlayer ?: return null
        return runCatching { if (player.isPlaying()) player.currentPosition() else null }.getOrNull()
    }

    override fun audioDurationMs(): Long? =
        runCatching { audioPlayer?.currentDuration() }.getOrNull()

    override fun seekAudio(positionMs: Long) {
        runCatching { audioPlayer?.seekTo(positionMs) }
            .onFailure { println("vesti: could not seek the audio player: $it") }
    }
}

/**
 * A file chooser sized relative to the main window. Swing's default preferred
 * size is sized for a small dialog and looks tiny next to the Compose UI,
 * which also applies the desktop host's Wayland scale on top of AWT's.
 */
private fun newFileChooser(title: String): JFileChooser {
    val chooser = JFileChooser()
    chooser.dialogTitle = title
    val parent = activeWindow()
    val parentWidth = parent?.width ?: 900
    val parentHeight = parent?.height ?: 650
    val width = (parentWidth * 0.65f).toInt().coerceIn(680, 1100)
    val height = (parentHeight * 0.65f).toInt().coerceIn(460, 760)
    chooser.preferredSize = Dimension(width, height)
    chooser.minimumSize = Dimension(560, 400)
    return chooser
}

/**
 * Scales the Swing chooser's fonts and row heights to match the Compose UI's
 * scale. On a Wayland session with fractional scaling AWT reports 1x while
 * Compose is drawn at the compositor's scale (1.75x on this setup), which
 * otherwise leaves the file list and controls tiny next to the app.
 */
private fun JFileChooser.scaleSwingContent(scale: Float) {
    if (scale <= 1.01f) return
    fun scaleComponent(component: Component) {
        component.font?.let { font ->
            component.font = font.deriveFont(font.size.toFloat() * scale)
        }
        if (component is JList<*>) {
            val metrics = component.getFontMetrics(component.font)
            component.fixedCellHeight = metrics.height + (4f * scale).roundToInt()
        } else if (component is JTable) {
            component.rowHeight = (component.rowHeight * scale).roundToInt()
        }
        if (component is Container) {
            for (child in component.components) scaleComponent(child)
        }
    }
    scaleComponent(this)
}

/** The topmost active window, used as the file chooser's parent. */
private fun activeWindow(): Window? =
    Window.getWindows().firstOrNull { it.isActive && it.isShowing }
        ?: Window.getWindows().firstOrNull { it.isShowing }

/** Coil's disk cache directory, created before the loader measures free space. */
private fun imageCacheDirectoryFile(): File =
    File(cacheDirectory(), "coil3_disk_cache").apply { mkdirs() }

private fun audioCacheDirectory(): File = File(cacheDirectory(), "audio")

/** Counts the files and bytes in a cache directory, tolerating a missing one. */
private fun directoryStats(directory: File): DiskCacheStats {
    var files = 0L
    var bytes = 0L
    if (directory.isDirectory) {
        directory.walkTopDown()
            .filter { it.isFile }
            .forEach {
                files++
                bytes += it.length()
            }
    }
    return DiskCacheStats(
        path = directory.absolutePath,
        usedBytes = bytes,
        fileCount = files,
    )
}

/** A stable cache file name for [url], keeping the audio extension. */
private fun audioFileName(url: String): String {
    val ext = url.substringBefore('#')
        .substringBefore('?')
        .substringAfterLast('/')
        .substringAfterLast('.', "")
        .takeIf { it.length in 1..5 && it.all(Char::isLetterOrDigit) }
        ?: "mp3"
    val digest = java.security.MessageDigest.getInstance("SHA-256")
        .digest(url.toByteArray())
        .joinToString("") { "%02x".format(it) }
        .take(32)
    return "$digest.$ext"
}

/**
 * Streams [url] into [file], reporting progress, and returns its path (or null
 * on failure). An existing non-empty file is reused; downloads land in a
 * `.part` file first so a failed attempt never poisons the cache.
 */
private fun downloadToFile(
    url: String,
    file: File,
    onProgress: (Double?) -> Unit,
): String? {
    if (file.exists() && file.length() > 0) {
        onProgress(1.0)
        return file.absolutePath
    }

    val targetFile = file.absoluteFile
    val parent = targetFile.parentFile ?: return null
    val tmp = runCatching {
        Files.createTempFile(parent.toPath(), ".${targetFile.name}.", ".part").toFile()
    }.getOrNull() ?: return null
    return runCatching {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Vesti")
        }
        try {
            connection.connect()
            val total = connection.contentLengthLong.takeIf { it > 0 }
            connection.inputStream.use { input ->
                tmp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var read = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        read += n
                        onProgress(total?.let { read.toDouble() / it })
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        try {
            Files.move(
                tmp.toPath(),
                targetFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        targetFile.absolutePath
    }.getOrElse {
        tmp.delete()
        null
    }
}
