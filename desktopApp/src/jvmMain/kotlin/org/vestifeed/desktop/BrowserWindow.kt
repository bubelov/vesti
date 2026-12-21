package org.vestifeed.desktop

import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Brings the browser to the front after a link has been handed to it.
 *
 * Under Wayland the compositor decides who gets the focus, and a window may take
 * it only with an xdg-activation token. The token is minted for a surface of the
 * client that asks for it, and nobody in this chain has one: Vesti draws through
 * XWayland, so it owns no Wayland surface, and the browser is started by the
 * launcher `Desktop.browse` ends in, which never has a window. The browser
 * therefore opens its tab behind Vesti, and the click changes nothing.
 *
 * KWin can still do it, because it runs KWin scripts handed to it over D-Bus for
 * this user, and a script may assign `workspace.activeWindow` directly, outside
 * the activation protocol. That is the route kdotool takes. It is KDE-specific:
 * on any other desktop this does nothing and the browser keeps whatever the
 * platform gives it.
 *
 * Best effort throughout — the URL has already been opened, so a session without
 * the tools, or a compositor that ignores the script, must not turn the click
 * into a failure.
 */
internal fun raiseBrowserWindow() {
    if (!isKdeSession()) return

    val browser = defaultBrowserWindowName()
    if (browser == null) {
        println("vesti: no default browser to focus; leaving the focus alone")
        return
    }
    executor.execute { raise(browser) }
}

private const val KWIN_SERVICE = "org.kde.KWin"
private const val SCRIPTING_PATH = "/Scripting"
private const val SCRIPTING_INTERFACE = "org.kde.kwin.Scripting"
private const val SCRIPT_INTERFACE = "org.kde.kwin.Script"

// How long the script stays loaded. That is what catches a browser that was not
// running yet: its window appears well after the click, and the script waits for
// the window instead of the app polling for it.
private const val SCRIPT_LIFETIME_SECONDS = 10L

// One thread for the whole session: it schedules the raise on a click and the
// unload ten seconds later, neither of which deserves a thread of its own.
private val executor = Executors.newSingleThreadScheduledExecutor { task ->
    Thread(task, "vesti-browser-focus").apply { isDaemon = true }
}

/**
 * Loads the script that focuses [browser]'s window and has KWin run it. KWin
 * numbers the scripts it holds, and the number is needed to run just this one:
 * the interface's `start()` would also re-run every other script in the
 * session, including the ones the user installed.
 */
private fun raise(browser: String) {
    // Unique per click, because a script is unloaded by name and a second click
    // before the first unload must not collide with it.
    val name = "vesti-raise-browser-${System.nanoTime()}"
    val tempDir = System.getProperty("java.io.tmpdir") ?: "/tmp"
    val script = File(tempDir, "$name.js")

    val id = runCatching {
        script.writeText(raiseScript(browser))
        parseScriptId(call(SCRIPTING_PATH, "$SCRIPTING_INTERFACE.loadScript", script.path, name))
    }.getOrNull()
    if (id == null) {
        script.delete()
        println("vesti: could not load the KWin script that focuses $browser")
        return
    }

    call("/Scripting/Script$id", "$SCRIPT_INTERFACE.run")

    executor.schedule({
        call(SCRIPTING_PATH, "$SCRIPTING_INTERFACE.unloadScript", name)
        script.delete()
    }, SCRIPT_LIFETIME_SECONDS, TimeUnit.SECONDS)
}

/** The id in a `loadScript` reply — `(5,)` from gdbus, `5` from qdbus — or -1. */
private fun parseScriptId(reply: String?): Int? =
    reply?.let { Regex("""-?\d+""").find(it)?.value?.toIntOrNull() }?.takeIf { it >= 0 }

/**
 * The script KWin runs: focus the browser's window, or, when the browser was not
 * running yet, the window the click is about to create.
 */
private fun raiseScript(browser: String): String {
    val target = browser.lowercase().escapeJs()
    return """
        var target = "$target";

        function matches(window) {
            if (!window) return false;
            var desktop = String(window.desktopFileName || "").toLowerCase();
            var resource = String(window.resourceClass || "").toLowerCase();
            return desktop === target || resource === target;
        }

        // The topmost window: a browser puts a link into its most recently used
        // one, which is not necessarily the first in the stacking order.
        function raiseExisting() {
            var windows = workspace.stackingOrder;
            for (var i = windows.length - 1; i >= 0; i--) {
                if (matches(windows[i])) {
                    workspace.activeWindow = windows[i];
                    return true;
                }
            }
            return false;
        }

        if (!raiseExisting()) {
            // Launched by this click: take the first matching window that
            // appears, then stop listening, so a window of the same app opening
            // later is left to KWin's own focus handling.
            var handler = function (window) {
                if (!matches(window)) return;
                workspace.windowAdded.disconnect(handler);
                workspace.activeWindow = window;
            };
            workspace.windowAdded.connect(handler);
        }
    """.trimIndent()
}

/**
 * Calls a KWin D-Bus method. `gdbus` comes first: it ships with glib, which any
 * desktop that has a browser installed carries, while the Qt tools (`qdbus6`)
 * are not part of a Plasma install by default.
 */
private fun call(path: String, method: String, vararg arguments: String): String? {
    for (cli in listOf("gdbus", "qdbus6", "qdbus")) {
        val command = if (cli == "gdbus") {
            listOf(
                cli, "call", "--session",
                "--dest", KWIN_SERVICE,
                "--object-path", path,
                "--method", method,
            )
        } else {
            listOf(cli, KWIN_SERVICE, path, method)
        } + arguments
        runCommand(*command.toTypedArray())?.let { return it }
    }
    return null
}

/**
 * What KWin knows the default browser's windows by: `firefox.desktop` is the
 * window class `firefox`. Null when the default is not a desktop application, in
 * which case there is nothing predictable to look for.
 */
private fun defaultBrowserWindowName(): String? {
    val xdg = runCommand("xdg-settings", "get", "default-web-browser")
        ?.lineSequence()
        ?.firstOrNull()
        ?.trim()
        ?.takeIf { it.endsWith(".desktop") }
        ?.removeSuffix(".desktop")
        ?.takeIf { it.isNotEmpty() }
    if (xdg != null) return xdg

    // `gio mime` prints a sentence on the first line ("Default application
    // for '…': firefox.desktop") followed by lists, so the desktop file name
    // has to be picked out rather than taken from the start of the output.
    val gio = runCommand("gio", "mime", "x-scheme-handler/https") ?: return null
    return Regex("""([A-Za-z0-9_.-]+)\.desktop\b""")
        .find(gio)
        ?.groupValues
        ?.get(1)
        ?.takeIf { it.isNotEmpty() }
}

/** KWin only exists in a KDE session, which names itself here. */
private fun isKdeSession(): Boolean =
    System.getenv("XDG_CURRENT_DESKTOP")
        ?.split(':')
        ?.any { it.equals("KDE", ignoreCase = true) } == true

/** A JavaScript string literal body safe to paste into the script. */
private fun String.escapeJs(): String = replace("\\", "\\\\")
    .replace("\"", "\\\"")
    .replace("\n", "\\n")
    .replace("\r", "\\r")
    .replace("\u2028", "\\u2028")
    .replace("\u2029", "\\u2029")
