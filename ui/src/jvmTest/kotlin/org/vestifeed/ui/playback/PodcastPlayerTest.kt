package org.vestifeed.ui.playback

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.vestifeed.db.Database
import org.vestifeed.db.table.LinkTable
import org.vestifeed.ui.AppState
import org.vestifeed.ui.VestiPlatform

class PodcastPlayerTest {

    private class FakePlatform : VestiPlatform {
        var playedUri: String? = null
        var playedTitle: String? = null
        var stopped = 0
        var position: Long? = 100L
        var duration: Long? = 1_000L

        override fun openUrl(url: String, useBuiltInBrowser: Boolean) = Unit
        override fun shareText(text: String) = Unit
        override suspend fun cacheAudio(url: String, onProgress: (Double?) -> Unit): String {
            onProgress(1.0)
            return "file:///episode.mp3"
        }

        override fun playAudio(uri: String, title: String, subtitle: String) {
            playedUri = uri
            playedTitle = title
        }

        override fun stopAudio() {
            stopped++
        }

        override fun audioPositionMs(): Long? = position
        override fun audioDurationMs(): Long? = duration
        override fun seekAudio(positionMs: Long) {
            position = positionMs
        }
    }

    private val row = LinkTable.AudioEnclosureRow(
        linkId = 1L,
        entryId = "entry",
        feedId = "feed",
        entryTitle = "Episode",
        entryPublished = Instant.parse("2026-12-01T10:00:00Z"),
        feedTitle = "Feed",
        href = "https://example.com/episode.mp3",
        type = "audio/mpeg",
        extEnclosureDownloadProgress = null,
        extCacheUri = null,
        extPlayed = false,
        extRead = false,
        extBookmarked = false,
    )

    @Test
    fun toggleStartsPlaybackAndKeepsItsState() = runBlocking {
        val db = Database(BundledSQLiteDriver(), ":memory:")
        db.connect()
        val platform = FakePlatform()
        val scope = CoroutineScope(Dispatchers.Default)
        val state = AppState(platform, db, scope, "test")
        val player = state.podcastPlayer

        player.toggle(row)
        withTimeout(2_000) {
            while (player.playingLinkId == null) delay(10)
        }

        assertEquals(1L, player.playingLinkId)
        assertEquals("Episode", player.playingTitle)
        assertEquals("file:///episode.mp3", platform.playedUri)
        assertEquals("Episode", platform.playedTitle)
        assertEquals(1_000L, player.durationMs)
        assertTrue(player.isActive)

        player.seek(500L)
        assertEquals(500L, player.positionMs)
        assertEquals(500L, platform.position)

        player.toggle(row)
        assertNull(player.playingLinkId)
        assertFalse(player.isActive)
        assertTrue(platform.stopped > 0)

        scope.cancel()
        db.close()
    }
}
