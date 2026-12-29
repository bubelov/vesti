package org.vestifeed.desktop

import java.io.File

class DesktopPathsTest {

    @kotlin.test.Test
    fun emptyOrRelativeXdgDataHomeFallsBackToDefault() {
        kotlin.test.assertEquals(
            File("/home/user/.local/share/vesti"),
            dataDirectoryFor("Linux", "/home/user") { if (it == "XDG_DATA_HOME") "" else null },
        )
        kotlin.test.assertEquals(
            File("/home/user/.local/share/vesti"),
            dataDirectoryFor("Linux", "/home/user") { if (it == "XDG_DATA_HOME") "relative" else null },
        )
        kotlin.test.assertEquals(
            File("/data/vesti"),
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

    @kotlin.test.Test
    fun emptyOrRelativeXdgCacheHomeFallsBackToDefault() {
        kotlin.test.assertEquals(
            File("/home/user/.cache/vesti"),
            cacheDirectoryFor("Linux", "/home/user") { if (it == "XDG_CACHE_HOME") "" else null },
        )
        kotlin.test.assertEquals(
            File("/home/user/.cache/vesti"),
            cacheDirectoryFor("Linux", "/home/user") { if (it == "XDG_CACHE_HOME") "relative" else null },
        )
        kotlin.test.assertEquals(
            File("/data/vesti"),
            cacheDirectoryFor("Linux", "/home/user") { if (it == "XDG_CACHE_HOME") "/data" else null },
        )
    }

    @kotlin.test.Test
    fun cacheDirectoryUsesPlatformLocations() {
        kotlin.test.assertEquals(
            File("/home/user/Library/Caches/Vesti"),
            cacheDirectoryFor("Darwin", "/home/user") { null },
        )
        kotlin.test.assertEquals(
            File("/home/user/Library/Caches/Vesti"),
            cacheDirectoryFor("Mac OS X", "/home/user") { null },
        )
        kotlin.test.assertEquals(
            File("/home/user/AppData/Local/Vesti"),
            cacheDirectoryFor("Windows 11", "/home/user") { if (it == "LOCALAPPDATA") "" else null },
        )
        kotlin.test.assertEquals(
            File("/local/Vesti"),
            cacheDirectoryFor("Windows 11", "/home/user") { if (it == "LOCALAPPDATA") "/local" else null },
        )
    }
}
