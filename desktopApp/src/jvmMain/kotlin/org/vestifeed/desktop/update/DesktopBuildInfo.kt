package org.vestifeed.desktop.update

import java.util.Properties

/**
 * The version this build was made at, written by the module's
 * `writeDesktopBuildInfo` and read back from the packaged resources. The values
 * are `:app`'s, so the AppImage and the APK always agree, and the build time is
 * the stamp `devtools publish` also puts in the published metadata.
 */
data class DesktopBuildInfo(
    val versionName: String,
    val versionCode: Int,
    val buildTime: Long,
) {
    companion object {
        private const val RESOURCE = "desktop-build.properties"

        fun load(): DesktopBuildInfo {
            val properties = Properties()
            DesktopBuildInfo::class.java.classLoader
                .getResourceAsStream(RESOURCE)
                ?.use(properties::load)
            return DesktopBuildInfo(
                versionName = properties.getProperty("versionName") ?: "dev",
                versionCode = properties.getProperty("versionCode")?.toIntOrNull() ?: 0,
                buildTime = properties.getProperty("buildTime")?.toLongOrNull() ?: 0L,
            )
        }
    }
}
