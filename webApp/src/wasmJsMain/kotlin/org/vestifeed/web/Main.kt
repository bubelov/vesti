package org.vestifeed.web

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import kotlinx.browser.document
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.vestifeed.db.Database
import org.vestifeed.og.OgImageFetcher
import org.vestifeed.ui.VestiApp
import org.w3c.dom.HTMLElement

private const val USER_AGENT = "Vesti/$WEB_VERSION_NAME (Web)"

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    val database = Database(
        driver = createWebDatabaseDriver(),
        path = "vesti.db",
    )

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    scope.launch {
        runCatching {
            OgImageFetcher(
                database,
                USER_AGENT,
                // A hidden tab is the browser's background: preview images can
                // wait until the reader comes back to it.
                isForeground = { !isPageHidden() },
            ).fetchAndWatch()
        }.onFailure {
            // Cancellation is the normal way this loop ends.
            if (it !is CancellationException) println("vesti: preview fetcher stopped: $it")
        }
    }

    // Compose empties its container when it starts, so it mounts in #app while
    // the shell's startup screen (index.html) sits beside it and stays up until
    // Compose has painted a frame.
    val container = document.getElementById("app") as? HTMLElement ?: document.body!!
    ComposeViewport(container) {
        WebApp(database)
    }
}

@Composable
private fun WebApp(database: Database) {
    LaunchedEffect(Unit) {
        // The HTML startup screen covers the canvas; drop it after the first
        // composed frame so the blank canvas is never visible, and mark the app
        // as started so the shell does not show its "taking too long" message.
        withFrameNanos { }
        lockCanvasTouchAction()
        document.documentElement?.setAttribute("data-app-ready", "true")
        document.getElementById("startup")?.remove()
    }

    VestiApp(
        platform = WebVestiPlatform(),
        database = database,
        userAgent = USER_AGENT,
    )
}

/**
 * Compose renders into a canvas inside an open shadow root and sets an inline
 * `touch-action: pan-y pinch-zoom` on it, which the shell's `canvas` rule
 * cannot reach across the shadow boundary. Lock every canvas, including
 * shadow-root ones, to `touch-action: none` so the browser leaves scrolling
 * and gestures to the app instead of taking them for page pan/zoom.
 */
@JsFun(
    """() => {
        const lock = (root) => {
            for (const el of root.querySelectorAll("*")) {
                if (el.tagName === "CANVAS") {
                    el.style.setProperty("touch-action", "none", "important");
                }
                if (el.shadowRoot) lock(el.shadowRoot);
            }
        };
        const app = document.getElementById("app");
        if (app) lock(app);
    }""",
)
private external fun lockCanvasTouchAction()

/**
 * Whether the tab is hidden. `Document.hidden` is not part of the DOM
 * declarations this target compiles against, so it is read directly.
 */
private fun isPageHidden(): Boolean = js("document.hidden")
