package org.vestifeed.desktop.update

import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Properties
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.vestifeed.desktop.dataDirectory
import org.vestifeed.ui.updates.UpdateInstallResult
import org.vestifeed.ui.updates.UpdateService
import org.vestifeed.update.APPIMAGE_BETA_ID
import org.vestifeed.update.UpdateManifest
import org.vestifeed.update.parseBuildMetadata

/**
 * The Linux AppImage's self-update channel: it reads the `appimage-beta` entry
 * of the published metadata and, when the entry describes a newer build,
 * downloads it beside the running AppImage, verifies its SHA-256, and replaces
 * the file. The caller then closes the app, which is what lets the replacement
 * run; the updater starts it meanwhile, waiting for this process to exit first.
 *
 * The AppImage runtime exposes the file it mounted as `APPIMAGE`, which is the
 * only reliable way back to the installed file: the running process itself is
 * the extracted AppRun, not the AppImage. Outside an AppImage — a
 * `./devtools run` build, or the .deb package — there is nothing to replace, so
 * there is no updater at all (see [forCurrentBuild]).
 */
class DesktopUpdateService(
    private val buildInfo: DesktopBuildInfo,
    private val appImage: File,
    private val userAgent: String,
    private val manifestUrl: String = UPDATE_METADATA_URL,
    private val dismissedFile: File = File(dataDirectory(), "updates.properties"),
) : UpdateService {

    override val currentVersionCode: Int = buildInfo.versionCode

    override val currentBuildTime: Long = buildInfo.buildTime

    override val currentVersionLabel: String = buildString {
        append(buildInfo.versionName)
        if (buildInfo.buildTime > 0) {
            append(" (")
            append(BUILD_DATE_FORMAT.format(Instant.ofEpochMilli(buildInfo.buildTime)))
            append(")")
        }
    }

    override suspend fun fetchLatest(): UpdateManifest? = withContext(Dispatchers.IO) {
        runCatching {
            val connection = (URI(manifestUrl).toURL().openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Accept", "application/json")
            }
            try {
                connection.inputStream.use { it.readBytes().decodeToString() }
            } finally {
                connection.disconnect()
            }
        }.getOrNull()?.let { parseBuildMetadata(it, APPIMAGE_BETA_ID) }
    }

    override fun isDismissed(buildTime: Long): Boolean = readDismissed() == buildTime

    override fun dismiss(buildTime: Long) {
        runCatching {
            val properties = Properties().apply { setProperty(DISMISSED_KEY, buildTime.toString()) }
            dismissedFile.parentFile?.mkdirs()
            dismissedFile.writer().use { writer ->
                properties.store(writer, "Vesti update prompts")
            }
        }.onFailure {
            // Losing this only means the prompt comes back on the next start.
            println("vesti: could not remember the dismissed update: $it")
        }
    }

    override suspend fun install(
        manifest: UpdateManifest,
        onProgress: (Double?) -> Unit,
    ): UpdateInstallResult = withContext(Dispatchers.IO) {
        try {
            replaceAppImage(manifest, onProgress)
            // Started before the caller closes the app: it waits for this
            // process to exit, so the new build never finds the instance lock
            // or the database still held.
            if (!scheduleRestart()) {
                return@withContext UpdateInstallResult.Failed(
                    "The update is installed, but it could not be started; reopen Vesti"
                )
            }
            UpdateInstallResult.RestartRequired
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            // The installed file is untouched unless the whole download passed its
            // checksum, so the running build is still the one on disk.
            println("vesti: desktop update failed: $t")
            UpdateInstallResult.Failed(t.message ?: "Could not install the update")
        }
    }

    /**
     * Downloads [manifest]'s AppImage and puts it where the running one is. The
     * new file only replaces the old one after it has passed the published
     * checksum, so a truncated or swapped download never becomes the app.
     */
    internal fun replaceAppImage(
        manifest: UpdateManifest,
        onProgress: (Double?) -> Unit,
    ) {
        val target = appImage.toPath().toRealPath()
        if (!Files.isRegularFile(target)) error("the AppImage is gone: $target")
        val directory = target.parent ?: error("the AppImage has no directory")
        if (!Files.isWritable(directory)) error("the AppImage's directory is not writable: $directory")

        val partial = Files.createTempFile(directory, ".vesti-update-", ".part")
        try {
            download(manifest, partial, onProgress)
            // An AppImage has to stay executable; keeping the old file's mode also
            // preserves anything the user set on it. Only fall back to adding
            // owner execute when POSIX permissions cannot be read (and never
            // widen group/other execute bits the old file did not have).
            val permissions = runCatching { Files.getPosixFilePermissions(target) }.getOrNull()
            if (permissions != null) {
                Files.setPosixFilePermissions(partial, permissions)
            } else {
                partial.toFile().setExecutable(true, true)
            }

            try {
                Files.move(
                    partial,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                // A filesystem without atomic renames still gets the file; the
                // window between delete and move is the only risk.
                Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (t: Throwable) {
            Files.deleteIfExists(partial)
            throw t
        }
    }

    private fun download(
        manifest: UpdateManifest,
        dest: Path,
        onProgress: (Double?) -> Unit,
    ) {
        val connection = (URI(manifest.apk).toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", userAgent)
        }
        try {
            val total = connection.contentLengthLong.takeIf { it > 0 }
            val digest = MessageDigest.getInstance("SHA-256")
            var read = 0L
            connection.inputStream.use { input ->
                FileOutputStream(dest.toFile()).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        read += count
                        onProgress(total?.let { read.toDouble() / it })
                    }
                }
            }

            if (manifest.sha256.isNotBlank()) {
                val actual = digest.digest().joinToString("") { byte -> "%02x".format(byte) }
                check(actual.equals(manifest.sha256, ignoreCase = true)) {
                    "The downloaded AppImage does not match its published checksum"
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Starts the replaced AppImage once this process has exited. Handing the
     * launch to a small shell that waits for our PID avoids the new process
     * opening the database or the icon its predecessor still has open, and
     * satisfies the single-instance lock the old process holds.
     */
    private fun scheduleRestart(): Boolean = runCatching {
        val pid = ProcessHandle.current().pid()
        ProcessBuilder(
            "sh",
            "-c",
            "while kill -0 $pid 2>/dev/null; do sleep 0.2; done; exec \"$1\"",
            "vesti-restart",
            appImage.absolutePath,
        ).start()
    }.isSuccess

    private fun readDismissed(): Long? = runCatching {
        val properties = Properties()
        dismissedFile.reader().use { properties.load(it) }
        properties.getProperty(DISMISSED_KEY)?.toLongOrNull()
    }.getOrNull()

    companion object {
        /** Where the published metadata lives; one entry per package format. */
        const val UPDATE_METADATA_URL = "https://vestifeed.org/releases/metadata.json"

        /** The key [dismiss] writes, and [isDismissed] reads. */
        private const val DISMISSED_KEY = "dismissedBuildTime"

        /**
         * The updater for this run, or null when the app is not an AppImage: a
         * development run or the .deb package has no single file to replace.
         */
        fun forCurrentBuild(): DesktopUpdateService? {
            val appImage = runningAppImage() ?: return null
            val buildInfo = DesktopBuildInfo.load()
            return DesktopUpdateService(
                buildInfo = buildInfo,
                appImage = appImage,
                userAgent = "Vesti/${buildInfo.versionName} (Desktop)",
            )
        }

        /** The AppImage file the runtime mounted, or null outside one. */
        fun runningAppImage(): File? = System.getenv("APPIMAGE")
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
            ?.takeIf { it.isFile }

        private val BUILD_DATE_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC)
    }
}
