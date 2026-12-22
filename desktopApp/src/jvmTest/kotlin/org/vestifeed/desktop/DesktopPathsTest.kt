package org.vestifeed.desktop

import java.io.File

class DesktopPathsTest {

    @kotlin.test.Test
    fun emptyOrRelativeXdgDataHomeFallsBackToDefault() {
        kotlin.test.assertEquals(
            File("/home/user/.local/share/Vesti"),
            dataDirectoryFor("Linux", "/home/user") { if (it == "XDG_DATA_HOME") "" else null },
        )
        kotlin.test.assertEquals(
            File("/home/user/.local/share/Vesti"),
            dataDirectoryFor("Linux", "/home/user") { if (it == "XDG_DATA_HOME") "relative" else null },
        )
        kotlin.test.assertEquals(
            File("/data/Vesti"),
            dataDirectoryFor("Linux", "/home/user") { if (it == "XDG_DATA_HOME") "/data" else null },
        )
    }

    @kotlin.test.Test
    fun emptyWindowsAppDataFallsBackToHome() {
        kotlin.test.assertEquals(
            File("/home/user/Vesti"),
            dataDirectoryFor("Windows 11", "/home/user") { if (it == "APPDATA") "" else null },
        )
    }

    @kotlin.test.Test
    fun darwinIsTreatedAsMacNotWindows() {
        kotlin.test.assertEquals(
            File("/home/user/Library/Application Support/Vesti"),
            dataDirectoryFor("Darwin", "/home/user") { null },
        )
    }
}
