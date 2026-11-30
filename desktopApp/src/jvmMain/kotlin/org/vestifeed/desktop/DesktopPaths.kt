package org.vestifeed.desktop

import java.io.File

/**
 * The per-user directory the desktop app keeps its state in: the database, the
 * instance lock, the saved window geometry and the remembered update prompts.
 * Follows each platform's convention rather than one shared path.
 */
internal fun dataDirectory(): File {
    val os = System.getProperty("os.name").lowercase()
    val home = System.getProperty("user.home")
    return when {
        os.contains("win") -> File(System.getenv("APPDATA") ?: home, "Vesti")
        os.contains("mac") -> File(home, "Library/Application Support/Vesti")
        else -> File(System.getenv("XDG_DATA_HOME") ?: "$home/.local/share", "Vesti")
    }
}
