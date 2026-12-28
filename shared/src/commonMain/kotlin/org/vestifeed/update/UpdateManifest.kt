package org.vestifeed.update

import kotlinx.serialization.Serializable
import org.vestifeed.json.vestiJson

/**
 * The build published at an update channel's manifest URL, e.g.
 * `https://vestifeed.org/builds/android-update-metadata.json`. `devtools deploy`
 * uploads it next to the APK, so an installed build can discover a newer one
 * without downloading it first.
 *
 * The published metadata is keyed by build id — see [parseBuildMetadata] — but
 * both channels describe the same five things, so one type covers them.
 */
@Serializable
data class UpdateManifest(
    /** Monotonic within a channel: a higher value is a newer build. */
    val versionCode: Int = 0,
    val versionName: String = "",
    /**
     * Build time in epoch milliseconds. The tie-breaker within one version
     * code, which a rebuild keeps at the release's value.
     */
    val buildTime: Long = 0L,
    /** Absolute URL of the package to download. */
    val apk: String = "",
    /**
     * The download's SHA-256. Android installs by the APK's signature instead;
     * the Linux updater verifies this before it replaces the running AppImage.
     */
    val sha256: String = "",
)

/** Parses a channel manifest, or null when [text] is not one. */
fun parseUpdateManifest(text: String): UpdateManifest? =
    runCatching { vestiJson.decodeFromString<UpdateManifest>(text) }.getOrNull()

/**
 * The metadata entry the Linux AppImage's update channel follows. The desktop
 * package carries no version of its own, so this is what lets a running
 * AppImage find a rebuild of itself.
 */
const val APPIMAGE_BETA_ID = "appimage-beta"

/**
 * One entry of `builds/metadata.json`, the file `devtools deploy` writes
 * beside the packages: a dictionary keyed by build id, one entry per platform
 * and package format, so the entries cannot collide.
 */
@Serializable
private data class BuildMetadataEntry(
    val code: Int = 0,
    val name: String = "",
    val buildTime: Long = 0L,
    val sha256: String = "",
    val url: String = "",
)

/** Parses the entry [id] of a published metadata file, or null when absent. */
fun parseBuildMetadata(text: String, id: String): UpdateManifest? = runCatching {
    val entries = vestiJson.decodeFromString<Map<String, BuildMetadataEntry>>(text)
    entries[id]?.let { entry ->
        UpdateManifest(
            versionCode = entry.code,
            versionName = entry.name,
            buildTime = entry.buildTime,
            apk = entry.url,
            sha256 = entry.sha256,
        )
    }
}.getOrNull()
