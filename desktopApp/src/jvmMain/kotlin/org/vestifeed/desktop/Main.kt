package org.vestifeed.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.awt.GraphicsEnvironment
import java.io.File
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.StandardOpenOption
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.swing.UIManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.system.exitProcess
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.skiko.SystemTheme
import org.jetbrains.skiko.currentSystemTheme
import org.vestifeed.db.Database
import org.vestifeed.desktop.resources.Res
import org.vestifeed.desktop.resources.icon
import org.vestifeed.desktop.update.DesktopBuildInfo
import org.vestifeed.og.OgImageFetcher
import org.vestifeed.ui.VestiApp

private val BUILD_INFO = DesktopBuildInfo.load()
private val USER_AGENT = "Vesti/${BUILD_INFO.versionName} (Desktop)"

// Holds the single-instance lock reachable for as long as the app runs: if the
// channel were collected, its cleaner would release the lock mid-session.
private var instanceLock: FileChannel? = null

fun main(args: Array<String>) {
    // One copy per user, because a second one would open the same SQLite file
    // and the same window. The lock is an OS file lock rather than a PID file:
    // the kernel drops it when the process dies, so a crash can never leave the
    // app permanently refusing to start.
    instanceLock = acquireInstanceLock()
    if (instanceLock == null) {
        System.err.println("vesti: another instance is already running")
        exitProcess(0)
    }

    // AWT paints the window and its panel before Skiko presents the first
    // Compose frame, and its default background is light. Paint it in the app
    // background from the start, so that moment does not read as a pale frame.
    val background = startupBackground()
    UIManager.put("Panel.background", background.toAwtColor())

    // Open and migrate the database while Compose is still warming up. The
    // window shows its splash without waiting for the migration, and the full
    // UI appears once both are ready (see startUi).
    val database = Database(BundledSQLiteDriver(), databaseFile().absolutePath)
    val databaseReady = CompletableFuture.runAsync {
        runCatching { runBlocking { database.connect() } }
            .onFailure { println("vesti: could not open the database at startup: $it") }
    }

    startUi(
        database = database,
        databaseReady = databaseReady,
        background = background,
        exitAfterFirstFrame = EXIT_AFTER_FIRST_FRAME in args,
    )
}

/**
 * Exits once the window has drawn its first full composition. The AppImage
 * build passes this to record a class-data-sharing archive: the run has to end
 * cleanly for the JVM to dump the classes loaded by the first frame.
 */
private const val EXIT_AFTER_FIRST_FRAME = "--exit-after-first-frame"

/** How long the splash stays up, even if everything is ready sooner. */
private const val MINIMUM_SPLASH_MILLIS = 400L

// The background of DarkColors/LightColors in ui/theme/Theme.kt. The splash is
// painted before the theme exists, so it cannot read them from there.
private val StartupDark = Color(0xFF121318)
private val StartupLight = Color(0xFFFBF8FF)

/**
 * The colour Compose will use for the window background, read before the theme
 * exists. Skiko's value is the same one Compose's `isSystemInDarkTheme` starts
 * from, so the AWT pre-paint and the first Compose frame agree.
 */
private fun startupBackground(): Color {
    val dark = runCatching { currentSystemTheme == SystemTheme.DARK }.getOrDefault(false)
    return if (dark) StartupDark else StartupLight
}

private fun Color.toAwtColor() = java.awt.Color(red, green, blue)

/** The insets AWT reports for a default decorated frame, e.g. 5/5 by 25/5. */
private fun awtFrameInsets(): java.awt.Insets = runCatching {
    var result: java.awt.Insets? = null
    val read = {
        val frame = javax.swing.JFrame()
        frame.addNotify()
        try {
            result = frame.insets
        } finally {
            frame.dispose()
        }
    }
    if (java.awt.EventQueue.isDispatchThread()) {
        read()
    } else {
        java.awt.EventQueue.invokeAndWait { read() }
    }
    result ?: java.awt.Insets(0, 0, 0, 0)
}.getOrDefault(java.awt.Insets(0, 0, 0, 0))

/**
 * The window's first frame, drawn while the database, the Compose tree and the
 * icon fonts are still loading. It deliberately depends on nothing from the app
 * besides the launcher artwork, so it can reach the surface immediately.
 */
@androidx.compose.runtime.Composable
private fun StartupScreen(background: Color) {
    Box(
        modifier = Modifier.fillMaxSize().background(background),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(Res.drawable.icon),
            contentDescription = null,
            modifier = Modifier.size(192.dp),
        )
    }
}

private fun startUi(
    database: Database,
    databaseReady: CompletableFuture<Void>,
    background: Color,
    exitAfterFirstFrame: Boolean,
) = application {
    val scope = remember { CoroutineScope(SupervisorJob() + Dispatchers.IO) }

    LaunchedEffect(Unit) {
        scope.launch {
            runCatching { OgImageFetcher(database, USER_AGENT).fetchAndWatch() }
                .onFailure {
                    // Cancellation is the normal way this loop ends.
                    if (it !is CancellationException) println("vesti: preview fetcher stopped: $it")
                }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            scope.cancel()
            database.close()
        }
    }

    // WindowState sizes are multiplied by AWT's density, which on Linux is 1
    // even on a fractional-scaled Wayland session (see waylandUiScale). KWin
    // still interprets the resulting XWayland pixels in compositor units, so
    // scale the requested default by the ratio to get 800x600 logical pixels.
    val toolkitScale = GraphicsEnvironment.getLocalGraphicsEnvironment()
        .defaultScreenDevice
        .defaultConfiguration
        .defaultTransform
        .scaleX
        .toFloat()
    val unitScale = toolkitScale.takeIf { it > 0f } ?: 1f
    val displayScale = remember(unitScale) { waylandUiScale(unitScale) }
    val windowScale = displayScale / unitScale
    // ComposeWindow subtracts its AWT frame insets from the requested size;
    // account for them so 800x600 is the visible client area, as in Ghostty.
    val frameInsets = remember { awtFrameInsets() }
    val defaultWindowSize = DpSize(
        (800f * windowScale + (frameInsets.left + frameInsets.right) / unitScale).dp,
        (600f * windowScale + (frameInsets.top + frameInsets.bottom) / unitScale).dp,
    )

    // The window manager stays free to remember and restore whatever size the
    // user last chose. The initial default matches Ghostty's 800x600 logical
    // pixels and starts centered on the screen.
    val windowState = rememberWindowState(
        size = defaultWindowSize,
        position = WindowPosition(Alignment.Center),
    )

    // The window's close button and an installed update both end the app.
    val closeApp = {
        // Halt rather than let AWT tear the window down: its shutdown hook
        // un-maximizes the window for a frame (the resize flash on quit) and
        // Skiko then draws onto an X visual that is already destroyed
        // (XVisualIDFromVisual). Nothing needs flushing on the way out — SQLite
        // commits as it goes and the kernel drops the instance lock.
        Runtime.getRuntime().halt(0)
    }
    val platform = remember(windowScale) { DesktopVestiPlatform(uiScale = windowScale) }
    // An update has already spawned its replacement, which waits for this
    // process to exit (see DesktopUpdateService).
    platform.exitForUpdate = closeApp

    Window(
        onCloseRequest = closeApp,
        title = "Vesti",
        // The vector mark, so the window/taskbar entry does not fall back to
        // the Java runtime's default icon and stays sharp at any scale factor
        // (the panel draws the same file through the icon theme).
        icon = painterResource(Res.drawable.icon),
        state = windowState,
    ) {
        // Before Skiko presents its surface, AWT draws the frame and the panel
        // behind it. Keep them in the app background, so that moment reads as
        // the app rather than a light flash.
        val awtBackground = background.toAwtColor()
        SideEffect {
            window.background = awtBackground
            window.contentPane.background = awtBackground
            window.contentPane.components.forEach { it.background = awtBackground }
        }

        // The database opens in parallel (see main), while the splash covers
        // the window startup. Hold the full UI back until it is ready and the
        // splash has had time to be a frame rather than a flicker.
        var windowShown by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            val startedAt = System.nanoTime()
            // Pick up the database before the full UI composes. A failure or a
            // very slow open is left to VestiApp's own connect(), which
            // surfaces the error.
            withContext(Dispatchers.IO) {
                runCatching { databaseReady.get(10, TimeUnit.SECONDS) }
            }
            val elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000
            if (elapsedMillis < MINIMUM_SPLASH_MILLIS) {
                delay(MINIMUM_SPLASH_MILLIS - elapsedMillis)
            }
            // One frame for the window-manager layout to reach the composition.
            withFrameNanos { }
            windowShown = true
        }

        if (!windowShown) {
            StartupScreen(background)
            return@Window
        }

        // Runs once the first composition has been applied — the closest thing
        // to "a window is on screen" this side of the surface can see. It is
        // what `./devtools run` waits for before it returns control (see
        // cmd_run_desktop), so an early failure does not look like a launch.
        LaunchedEffect(Unit) {
            println("vesti: first composition committed")
            if (exitAfterFirstFrame) {
                // The class-data archive is written on a clean JVM exit, so the
                // recording run closes through Compose instead of halting.
                delay(500)
                exitApplication()
            }
        }

        // Compose Desktop has no native Wayland backend on Linux: it runs on
        // XWayland, whose AWT toolkit only reports whole-number scales. A 275%
        // session therefore arrives as 200%, so use the compositor's fractional
        // scale recovered above as the density of this window's content.
        // Outside a Wayland session, and on the other platforms, the helper
        // returns the toolkit's value unchanged.
        val toolkitDensity = LocalDensity.current
        val uiDensity = remember(displayScale, toolkitDensity.fontScale) {
            Density(displayScale, toolkitDensity.fontScale)
        }

        VestiApp(
            platform = platform,
            database = database,
            userAgent = USER_AGENT,
            density = uiDensity,
        )
    }
}

/**
 * Takes this user's data directory for the lifetime of the process. Returns null
 * when another process already holds it, which is how a second launch knows to
 * exit instead of fighting the first one over the SQLite file.
 */
private fun acquireInstanceLock(): FileChannel? {
    val directory = dataDirectory().apply { mkdirs() }
    val channel = FileChannel.open(
        File(directory, "instance.lock").toPath(),
        StandardOpenOption.CREATE,
        StandardOpenOption.WRITE,
    )
    val locked = try {
        channel.tryLock() != null
    } catch (_: OverlappingFileLockException) {
        // Another classloader in this JVM holds the same file — still a duplicate.
        false
    }
    if (!locked) {
        channel.close()
        return null
    }
    return channel
}

/**
 * The per-user database location, following each platform's convention:
 * `%APPDATA%\Vesti` on Windows, `~/Library/Application Support/Vesti` on macOS
 * and the XDG data directory elsewhere.
 */
private fun databaseFile(): File {
    val directory = dataDirectory().apply { mkdirs() }
    return File(directory, Database.NAME)
}
