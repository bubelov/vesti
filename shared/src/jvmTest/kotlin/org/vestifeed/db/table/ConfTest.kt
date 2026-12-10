package org.vestifeed.db.table

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.vestifeed.db.Database
import org.vestifeed.db.testDb

class ConfTest {

    private lateinit var db: Database

    @Before
    fun before() {
        db = testDb()
    }

    @Test
    fun confSchema_constants() {
        assertEquals("embedded", ConfTable.Backend.Embedded.name.lowercase())
        assertEquals("miniflux", ConfTable.Backend.Miniflux.name.lowercase())
    }

    @Test
    fun confSchema_createTableStatement() {
        val statement = ConfTable.SCHEMA
        assertTrue(statement.contains("CREATE TABLE conf"))
        assertTrue(statement.contains("backend TEXT"))
        assertTrue(statement.contains("miniflux_url TEXT"))
        assertTrue(statement.contains("background_sync_interval_millis INTEGER NOT NULL"))
        assertTrue(statement.contains("entry_body_font_size INTEGER NOT NULL"))
        assertTrue(statement.contains("use_built_in_audio_player INTEGER NOT NULL"))
        assertTrue(statement.contains("show_tags_tab INTEGER NOT NULL"))
        assertTrue(statement.contains("show_podcasts_tab INTEGER NOT NULL"))
        assertTrue(statement.contains("last_sync_at TEXT"))
        assertTrue(statement.contains("last_prune_at TEXT"))
    }

    @Test
    fun confDefaults_values() {
        val defaultConf = ConfTable.defaultConf()
        assertEquals(null, defaultConf.backend)
        assertEquals(null, defaultConf.minifluxUrl)
        assertEquals(null, defaultConf.minifluxToken)
        assertEquals(null, defaultConf.minifluxIncrementalSyncTimestamp)
        assertTrue(defaultConf.showPreviewImages)
        assertTrue(defaultConf.cropPreviewImages)
        assertTrue(defaultConf.syncOnStartup)
        assertTrue(defaultConf.syncInBackground)
        assertEquals(10800000L, defaultConf.backgroundSyncIntervalMillis)
        assertTrue(defaultConf.useBuiltInBrowser)
        assertTrue(defaultConf.showPreviewText)
        assertEquals(16, defaultConf.entryBodyFontSize)
        assertTrue(defaultConf.useBuiltInAudioPlayer)
        assertFalse(defaultConf.showTagsTab)
        assertTrue(defaultConf.showPodcastsTab)
        assertEquals(ConfTable.EntriesView.Cards, defaultConf.entriesView)
        assertNull(defaultConf.lastSyncAt)
        assertNull(defaultConf.lastPruneAt)
    }

    @Test
    fun isConfigured_requiresMinifluxCredentials() {
        val miniflux = ConfTable.defaultConf().copy(
            backend = ConfTable.Backend.Miniflux,
            minifluxUrl = "https://reader.example.com",
            minifluxToken = "token",
        )

        assertTrue(miniflux.isConfigured)
        assertFalse(miniflux.copy(minifluxUrl = null).isConfigured)
        assertFalse(miniflux.copy(minifluxToken = null).isConfigured)
        assertFalse(miniflux.copy(minifluxUrl = "  ").isConfigured)
        assertFalse(miniflux.copy(minifluxToken = "").isConfigured)
    }

    @Test
    fun isConfigured_embeddedNeedsNoCredentialsAndNoBackendIsNotConfigured() {
        assertTrue(
            ConfTable.defaultConf().copy(backend = ConfTable.Backend.Embedded).isConfigured,
        )
        assertFalse(ConfTable.defaultConf().isConfigured)
    }

    @Test
    fun confQueries_select_emptyReturnsDefault() = runBlocking<Unit> {
        val result = db.conf.select()
        val defaultConf = ConfTable.defaultConf()
        assertEquals(defaultConf.backend, result.backend)
        assertEquals(defaultConf.backgroundSyncIntervalMillis, result.backgroundSyncIntervalMillis)
    }

    @Test
    fun confQueries_insertAndSelect() = runBlocking<Unit> {
        val conf = createConf()
        db.conf.insert(conf)

        val result = db.conf.select()
        assertEquals(conf.backend, result.backend)
        assertEquals(conf.minifluxUrl, result.minifluxUrl)
        assertEquals(conf.minifluxToken, result.minifluxToken)
        assertEquals(conf.minifluxIncrementalSyncTimestamp, result.minifluxIncrementalSyncTimestamp)
        assertEquals(conf.showPreviewImages, result.showPreviewImages)
        assertEquals(conf.cropPreviewImages, result.cropPreviewImages)
        assertEquals(conf.syncOnStartup, result.syncOnStartup)
        assertEquals(conf.syncInBackground, result.syncInBackground)
        assertEquals(conf.backgroundSyncIntervalMillis, result.backgroundSyncIntervalMillis)
        assertEquals(conf.useBuiltInBrowser, result.useBuiltInBrowser)
        assertEquals(conf.showPreviewText, result.showPreviewText)
        assertEquals(conf.entryBodyFontSize, result.entryBodyFontSize)
        assertEquals(conf.useBuiltInAudioPlayer, result.useBuiltInAudioPlayer)
        assertEquals(conf.showTagsTab, result.showTagsTab)
        assertEquals(conf.showPodcastsTab, result.showPodcastsTab)
        assertEquals(conf.entriesView, result.entriesView)
        assertEquals(conf.lastSyncAt, result.lastSyncAt)
        assertEquals(conf.lastPruneAt, result.lastPruneAt)
    }

    /**
     * The table is a singleton: a second insert must replace the first row
     * rather than append one that `select` could shadow.
     */
    @Test
    fun confQueries_insert_replacesExisting() = runBlocking<Unit> {
        db.conf.insert(createConf(backend = ConfTable.Backend.Embedded))
        db.conf.insert(createConf(backend = ConfTable.Backend.Miniflux))

        assertEquals(1L, db.readStats().tables.first { it.name == "conf" }.rowCount)
        assertEquals(ConfTable.Backend.Miniflux, db.conf.select().backend)
    }

    @Test
    fun confQueries_update() = runBlocking<Unit> {
        val initialConf = createConf(
            backend = ConfTable.Backend.Embedded,
            showPreviewImages = false,
        )
        db.conf.insert(initialConf)

        db.conf.update { it.copy(backend = ConfTable.Backend.Miniflux, showPreviewImages = true) }

        val result = db.conf.select()
        assertEquals(ConfTable.Backend.Miniflux, result.backend)
        assertTrue(result.showPreviewImages)
    }

    @Test
    fun confQueries_delete() = runBlocking<Unit> {
        val conf = createConf()
        db.conf.insert(conf)
        assertEquals(conf.backend, db.conf.select().backend)

        db.conf.delete()
        val defaultConf = ConfTable.defaultConf()
        assertEquals(defaultConf.backend, db.conf.select().backend)
    }

    /**
     * `ConfTable.update` opens a transaction of its own, so calling it from
     * inside `Database.transaction` used to issue a second `BEGIN` and make
     * SQLite fail with "cannot start a transaction within a transaction".
     * Miniflux's incremental sync does exactly this while advancing its cursor
     * after marking an entry read.
     */
    @Test
    fun confQueries_updateNestedInOuterTransaction() = runBlocking<Unit> {
        db.conf.insert(createConf(backend = ConfTable.Backend.Embedded))

        db.transaction {
            db.conf.update { it.copy(backend = ConfTable.Backend.Miniflux) }
        }

        assertEquals(ConfTable.Backend.Miniflux, db.conf.select().backend)
    }

    @Test
    fun confQueries_updatePartialFields() = runBlocking<Unit> {
        db.conf.insert(createConf(showPreviewImages = false))
        db.conf.update { it.copy(syncOnStartup = false) }
        val result = db.conf.select()
        assertEquals(false, result.showPreviewImages)
        assertFalse(result.syncOnStartup)
    }

    @Test
    fun confQueries_showTagsTab_roundTrips() = runBlocking<Unit> {
        db.conf.insert(createConf(showTagsTab = false))
        assertFalse(db.conf.select().showTagsTab)

        db.conf.update { it.copy(showTagsTab = true) }
        assertTrue(db.conf.select().showTagsTab)

        db.conf.update { it.copy(showTagsTab = false) }
        assertFalse(db.conf.select().showTagsTab)
    }

    @Test
    fun confQueries_language_roundTrips() = runBlocking<Unit> {
        // null means "follow the system locale" (the default).
        db.conf.insert(createConf())
        assertNull(db.conf.select().language)

        db.conf.update { it.copy(language = "ru") }
        assertEquals("ru", db.conf.select().language)

        db.conf.update { it.copy(language = null) }
        assertNull(db.conf.select().language)
    }

    @Test
    fun confQueries_showPodcastsTab_roundTrips() = runBlocking<Unit> {
        db.conf.insert(createConf(showPodcastsTab = false))
        assertFalse(db.conf.select().showPodcastsTab)

        db.conf.update { it.copy(showPodcastsTab = true) }
        assertTrue(db.conf.select().showPodcastsTab)

        db.conf.update { it.copy(showPodcastsTab = false) }
        assertFalse(db.conf.select().showPodcastsTab)
    }

    private fun createConf(
        backend: ConfTable.Backend = ConfTable.Backend.Embedded,
        minifluxUrl: String = "https://miniflux.example.com",
        minifluxToken: String = "miniflux-token",
        minifluxIncrementalSyncTimestamp: String? = "2024-01-01T00:00:00Z",
        showPreviewImages: Boolean = true,
        cropPreviewImages: Boolean = false,
        syncOnStartup: Boolean = false,
        syncInBackground: Boolean = false,
        backgroundSyncIntervalMillis: Long = 3600000L,
        useBuiltInBrowser: Boolean = false,
        showPreviewText: Boolean = false,
        entryBodyFontSize: Int = 20,
        showAuthorName: Boolean = false,
        useBuiltInAudioPlayer: Boolean = false,
        showTagsTab: Boolean = false,
        showPodcastsTab: Boolean = false,
        entriesView: ConfTable.EntriesView = ConfTable.EntriesView.List,
        lastSyncAt: String? = "2026-11-12T05:00:00Z",
        lastPruneAt: String? = "2026-11-12T05:01:00Z",
    ) = ConfTable.Conf(
        backend = backend,
        minifluxUrl = minifluxUrl,
        minifluxToken = minifluxToken,
        minifluxIncrementalSyncTimestamp = minifluxIncrementalSyncTimestamp,
        showPreviewImages = showPreviewImages,
        cropPreviewImages = cropPreviewImages,
        syncOnStartup = syncOnStartup,
        syncInBackground = syncInBackground,
        backgroundSyncIntervalMillis = backgroundSyncIntervalMillis,
        useBuiltInBrowser = useBuiltInBrowser,
        showPreviewText = showPreviewText,
        entryBodyFontSize = entryBodyFontSize,
        showAuthorName = showAuthorName,
        useBuiltInAudioPlayer = useBuiltInAudioPlayer,
        showTagsTab = showTagsTab,
        showPodcastsTab = showPodcastsTab,
        entriesView = entriesView,
        lastSyncAt = lastSyncAt,
        lastPruneAt = lastPruneAt,
    )
}
