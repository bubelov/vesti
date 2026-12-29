package org.vestifeed.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.vestifeed.ui.diagnostics.DiskCacheStats
import org.vestifeed.ui.playback.PlaybackSession
import org.vestifeed.ui.updates.AndroidUpdateService
import org.vestifeed.ui.updates.UpdateService

/** Android implementation of the shared UI's platform services. */
class AndroidVestiPlatform(
    private val context: Context,
    updateManifestUrl: String = "",
    buildTime: Long = 0L,
    private val userAgent: String = "",
) : VestiPlatform {

    /**
     * Registered with the host Activity so the system document picker returns
     * the chosen destination URI. Null when the platform was constructed with
     * a non-Activity context (for example a background worker), which simply
     * cannot show the picker.
     */
    private val createDocument: ActivityResultLauncher<String>? =
        (context as? ComponentActivity)?.registerForActivityResult(
            ActivityResultContracts.CreateDocument("application/gzip")
        ) { uri ->
            val pending = pendingSave
            pendingSave = null
            pending?.complete(uri)
        }

    private var pendingSave: CompletableDeferred<Uri?>? = null

    /** Registered for the backup restore file picker; see [createDocument]. */
    private val openDocument: ActivityResultLauncher<Array<String>>? =
        (context as? ComponentActivity)?.registerForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            val pending = pendingOpen
            pendingOpen = null
            pending?.complete(uri)
        }

    private var pendingOpen: CompletableDeferred<Uri?>? = null

    /**
     * Enabled for release builds that publish an update manifest. A build
     * without one — debug — reports no channel so the update check stays
     * hidden.
     */
    override val updates: UpdateService? =
        updateManifestUrl.takeIf { it.isNotBlank() }?.let {
            AndroidUpdateService(context, it, buildTime, userAgent)
        }

    // Android opens links in an in-app Custom Tab when the setting is on.
    override val supportsBuiltInBrowser: Boolean = true

    /**
     * Installed by the Android host, which owns the WorkManager scheduler: the
     * UI module must not depend on WorkManager, and the host is the only place
     * that knows how to enqueue the work. Null leaves background sync inert,
     * which is what a host without a scheduler would want anyway.
     */
    var backgroundSyncScheduler: ((enabled: Boolean, intervalMillis: Long) -> Unit)? = null

    override fun applyBackgroundSync(enabled: Boolean, intervalMillis: Long) {
        backgroundSyncScheduler?.invoke(enabled, intervalMillis)
    }

    override fun openUrl(url: String, useBuiltInBrowser: Boolean) {
        val uri = Uri.parse(url)
        if (useBuiltInBrowser) {
            runCatching {
                CustomTabsIntent.Builder().build().launchUrl(context, uri)
            }.onFailure { openExternally(uri) }
        } else {
            openExternally(uri)
        }
    }

    private fun openExternally(uri: Uri) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { println("vesti: could not open $uri: $it") }
    }

    override fun shareText(text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(
            Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    override suspend fun saveGzippedTextFile(fileName: String, content: String): SaveFileResult {
        val launcher = createDocument ?: return SaveFileResult.Failed

        val uri = withContext(Dispatchers.Main) {
            val pending = CompletableDeferred<Uri?>()
            pendingSave = pending
            try {
                launcher.launch(fileName)
                pending.await()
            } finally {
                if (pendingSave === pending) pendingSave = null
            }
        } ?: return SaveFileResult.Cancelled

        return withContext(Dispatchers.IO) {
            try {
                val stream = context.contentResolver.openOutputStream(uri)
                    ?: return@withContext SaveFileResult.Failed
                stream.use { out ->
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
        val launcher = openDocument ?: return BackupFileResult.Failed(null)

        val uri = withContext(Dispatchers.Main) {
            val pending = CompletableDeferred<Uri?>()
            pendingOpen = pending
            try {
                // Some document providers report `.sql.gz` as an unknown type
                // or text/plain, so do not filter by MIME type; the shared
                // parser validates the contents instead.
                launcher.launch(arrayOf("*/*"))
                pending.await()
            } finally {
                if (pendingOpen === pending) pendingOpen = null
            }
        } ?: return BackupFileResult.Cancelled

        return withContext(Dispatchers.IO) {
            try {
                val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: return@withContext BackupFileResult.Failed(null)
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
        get() = File(context.cacheDir, "coil3_disk_cache").apply { mkdirs() }.absolutePath

    override suspend fun audioCacheStats(): DiskCacheStats? = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, "audio")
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
        DiskCacheStats(
            path = directory.absolutePath,
            usedBytes = bytes,
            fileCount = files,
        )
    }

    override suspend fun cacheAudio(url: String, onProgress: (Double?) -> Unit): String? =
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "audio").apply { mkdirs() }
            downloadToFile(
                url,
                File(dir, audioFileName(url)),
                onProgress,
                userAgent = userAgent.ifBlank { "Vesti" },
            )
        }

    /**
     * Playback lives in [org.vestifeed.ui.playback.VestiPlaybackService], not in
     * this activity: a player owned by the activity stops when the process is
     * frozen with the screen off, which is exactly what used to happen.
     */
    override fun playAudio(uri: String, title: String, subtitle: String) {
        PlaybackSession.play(context, audioUri(uri), title, subtitle)
    }

    override fun stopAudio() {
        PlaybackSession.stop()
    }

    override fun audioPositionMs(): Long? = PlaybackSession.positionMs()

    override fun audioDurationMs(): Long? = PlaybackSession.durationMs()

    override fun seekAudio(positionMs: Long) {
        PlaybackSession.seek(positionMs)
    }
}

/**
 * [cacheAudio] hands back a file path, which MediaPlayer used to accept; a
 * MediaItem needs a URI. A path is turned into a `file://` one, anything with a
 * scheme (a streamed enclosure) is used as-is.
 */
private fun audioUri(uri: String): Uri =
    if (uri.contains("://")) Uri.parse(uri) else Uri.fromFile(File(uri))

/** A stable cache file name for [url], keeping the audio extension. */
private fun audioFileName(url: String): String {
    val ext = url.substringBefore('#')
        .substringBefore('?')
        .substringAfterLast('/')
        .substringAfterLast('.', "")
        .takeIf { it.length in 1..5 && it.all(Char::isLetterOrDigit) }
        ?: "mp3"
    return "${url.hashCode().toUInt().toString(16)}.$ext"
}

/**
 * Streams [url] into [file], reporting progress, and returns its path (or null
 * on failure). When [reuseExisting] is set, an existing non-empty file is
 * reused; otherwise it is always re-downloaded (an update must not serve a
 * stale APK). Downloads land in a `.part` file first so a failed attempt never
 * poisons the cache. When [expectedSha256] is non-blank, the download must
 * match it before the file is moved into place.
 */
internal fun downloadToFile(
    url: String,
    file: File,
    onProgress: (Double?) -> Unit,
    reuseExisting: Boolean = true,
    userAgent: String = "Vesti",
    expectedSha256: String? = null,
): String? {
    if (reuseExisting && file.exists() && file.length() > 0) {
        onProgress(1.0)
        return file.absolutePath
    }

    val targetFile = file.absoluteFile
    val parent = targetFile.parentFile ?: return null
    val tmp = runCatching {
        Files.createTempFile(parent.toPath(), ".${targetFile.name}.", ".part").toFile()
    }.getOrNull() ?: return null
    return runCatching {
        val expectedHash = expectedSha256?.takeIf { it.isNotBlank() }
        val digest = expectedHash?.let { MessageDigest.getInstance("SHA-256") }
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", userAgent)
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
                        digest?.update(buffer, 0, n)
                        read += n
                        onProgress(total?.let { read.toDouble() / it })
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        if (expectedHash != null) {
            val actual = digest!!.digest().joinToString("") { byte -> "%02x".format(byte) }
            check(actual.equals(expectedHash, ignoreCase = true)) {
                "The downloaded APK does not match its published checksum"
            }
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
