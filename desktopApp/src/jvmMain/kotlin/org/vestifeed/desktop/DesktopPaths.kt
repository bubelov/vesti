package org.vestifeed.desktop

import java.io.File

/**
 * The per-user directory the desktop app keeps its state in: the database, the
 * instance lock, the saved window geometry and the remembered update prompts.
 * Follows each platform's convention rather than one shared path.
 */
internal fun dataDirectory(): File =
    dataDirectoryFor(
        osName = System.getProperty("os.name"),
        home = System.getProperty("user.home"),
        env = System::getenv,
    )

/**
 * The per-user directory the desktop app keeps disposable caches in: Coil's
 * image cache and downloaded audio enclosures. Linux follows the XDG cache
 * directory; macOS and Windows use their platform cache locations.
 */
internal fun cacheDirectory(): File =
    cacheDirectoryFor(
        osName = System.getProperty("os.name"),
        home = System.getProperty("user.home"),
        env = System::getenv,
    )

/**
 * Implemented with its inputs injected so the path rules can be tested. An
 * empty or relative XDG_DATA_HOME/APPDATA is ignored (the XDG spec requires
 * absolute paths), falling back to the default under the home directory.
 */
internal fun dataDirectoryFor(
    osName: String,
    home: String,
    env: (String) -> String?,
): File {
    val os = osName.lowercase()
    fun envDir(name: String): String? = env(name)
        ?.takeIf { it.isNotBlank() }
        ?.let(::File)
        ?.takeIf { it.isAbsolute }
        ?.path
    return when {
        // Check macOS before Windows: "Darwin" also contains "win".
        os.contains("mac") || os.contains("darwin") ->
            File(home, "Library/Application Support/Vesti")
        os.contains("win") -> File(envDir("APPDATA") ?: home, "Vesti")
        else -> File(envDir("XDG_DATA_HOME") ?: "$home/.local/share", "vesti")
    }
}

/**
 * Implemented with its inputs injected so the path rules can be tested. An
 * empty or relative XDG_CACHE_HOME/LOCALAPPDATA is ignored, falling back to the
 * default under the home directory.
 */
internal fun cacheDirectoryFor(
    osName: String,
    home: String,
    env: (String) -> String?,
): File {
    val os = osName.lowercase()
    fun envDir(name: String): String? = env(name)
        ?.takeIf { it.isNotBlank() }
        ?.let(::File)
        ?.takeIf { it.isAbsolute }
        ?.path
    return when {
        // Check macOS before Windows: "Darwin" also contains "win".
        os.contains("mac") || os.contains("darwin") ->
            File(home, "Library/Caches/Vesti")
        os.contains("win") ->
            File(envDir("LOCALAPPDATA") ?: "$home/AppData/Local", "Vesti")
        else -> File(envDir("XDG_CACHE_HOME") ?: "$home/.cache", "vesti")
    }
}
