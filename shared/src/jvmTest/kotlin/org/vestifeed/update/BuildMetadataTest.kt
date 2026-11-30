package org.vestifeed.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Reading the published metadata: the file `devtools publish` writes beside the
 * packages, keyed by build id, where the Linux AppImage finds its own entry.
 */
class BuildMetadataTest {

    private val metadata = """
        {
          "android-beta": {
            "code": 24,
            "name": "0.4.3",
            "buildTime": 1796034093825,
            "sha256": "8bb4ca7565f3278e2d8c0ea1e12a41c858a7f4170d0058d109d5f9532483f516",
            "url": "https://vestifeed.org/releases/vesti-beta.apk"
          },
          "appimage-beta": {
            "code": 24,
            "name": "0.4.3",
            "buildTime": 1796034093825,
            "sha256": "4373aed4628a450160dcd3e8fb6e495514d6f89a9f1537698602fc71041f5053",
            "url": "https://vestifeed.org/releases/vesti-beta.AppImage"
          }
        }
    """.trimIndent()

    @Test
    fun theAppImageEntryIsSelectedByItsOwnId() {
        assertEquals(
            UpdateManifest(
                versionCode = 24,
                versionName = "0.4.3",
                buildTime = 1_796_034_093_825L,
                apk = "https://vestifeed.org/releases/vesti-beta.AppImage",
                sha256 = "4373aed4628a450160dcd3e8fb6e495514d6f89a9f1537698602fc71041f5053",
            ),
            parseBuildMetadata(metadata, APPIMAGE_BETA_ID),
        )
    }

    @Test
    fun anUnknownIdIsNullNotAnotherEntry() {
        // Reading the APK entry through the AppImage channel (or vice versa)
        // would offer the wrong file as an update.
        assertNull(parseBuildMetadata("""{"android-beta":{"code":9,"url":"x"}}""", APPIMAGE_BETA_ID))
        assertNull(parseBuildMetadata("{}", APPIMAGE_BETA_ID))
    }

    @Test
    fun anEntryMissingFieldsParsesAsTheDefaults() {
        assertEquals(UpdateManifest(), parseBuildMetadata("""{"appimage-beta":{}}""", APPIMAGE_BETA_ID))
    }

    @Test
    fun rejectsTextThatIsNotMetadata() {
        assertNull(parseBuildMetadata("<html>not found</html>", APPIMAGE_BETA_ID))
    }
}
