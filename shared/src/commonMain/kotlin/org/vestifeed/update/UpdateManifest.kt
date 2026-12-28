package org.vestifeed.update

import kotlinx.serialization.Serializable
import org.vestifeed.json.vestiJson

/**
 * The build published at an update channel's metadata URL, e.g.
 * `https://vestifeed.org/builds/android-update-metadata.json` or
 * `https://vestifeed.org/builds/linux-update-metadata.json`. `devtools deploy`
 * uploads it next to the package, so an installed build can discover a newer
 * one without downloading it first.
 *
 * Both channels describe the same five things, so one type covers them.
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
     * The download's SHA-256. When published, both the Android updater and the
     * Linux updater verify it before installing the package.
     */
    val sha256: String = "",
)

/** Parses a channel manifest, or null when [text] is not one. */
fun parseUpdateManifest(text: String): UpdateManifest? =
    runCatching { vestiJson.decodeFromString<UpdateManifest>(text) }.getOrNull()
