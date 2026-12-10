package org.vestifeed.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.vestifeed.db.table.ConfTable
import org.vestifeed.db.table.EntryTable
import org.vestifeed.db.table.FeedTagTable
import org.vestifeed.db.table.FeedTable
import org.vestifeed.db.table.LinkTable
import org.vestifeed.db.table.TagTable
import org.vestifeed.parser.AtomLinkRel
import java.io.File

class DatabaseMigrationTest {

    private lateinit var dbFile: File

    @Before
    fun before() {
        dbFile = File.createTempFile("vesti-migration-test", ".db")
    }

    @After
    fun after() {
        dbFile.delete()
    }

    /**
     * The `conf` table as it looked from v6 through v9. The tests for the
     * link/entry migrations start from a partial schema, but the version chain
     * now always runs into the v9→v10 `entries_view` ALTER, so `conf` must
     * exist.
     */
    private val confSchemaV7 = """
        CREATE TABLE conf (
            backend TEXT,
            miniflux_url TEXT,
            miniflux_token TEXT,
            minifluxIncrementalSyncTimestamp TEXT,
            show_preview_images INTEGER NOT NULL,
            crop_preview_images INTEGER NOT NULL,
            sync_on_startup INTEGER NOT NULL,
            sync_in_background INTEGER NOT NULL,
            background_sync_interval_millis INTEGER NOT NULL,
            use_built_in_browser INTEGER NOT NULL,
            show_preview_text INTEGER NOT NULL,
            entry_body_font_size INTEGER NOT NULL,
            show_author_name INTEGER NOT NULL DEFAULT 0,
            use_built_in_audio_player INTEGER NOT NULL DEFAULT 0,
            show_tags_tab INTEGER NOT NULL DEFAULT 0,
            show_podcasts_tab INTEGER NOT NULL DEFAULT 0
        ) STRICT;
    """.trimIndent()

    /**
     * The `conf` table as it looked up to v18. A test that starts an older
     * database must not begin with the newest column already present, or the
     * v18→v19 ALTER adds it twice.
     */
    private fun SQLiteConnection.confSchemaBeforeV19() {
        execSQL(ConfTable.SCHEMA)
        execSQL("ALTER TABLE conf DROP COLUMN deepseek_api_key;")
    }

    /**
     * The `tag` / `feed_tag` tables, which every schema from v5 on has: the
     * v4→v5 step creates them, and the later chain keeps indexing them (the
     * v21→v22 step adds `index_feed_tag_by_tag`). A fixture that boots at v5
     * or above must therefore carry both.
     */
    private fun SQLiteConnection.tagTablesFromV5() {
        execSQL(TagTable.SCHEMA)
        execSQL(FeedTagTable.SCHEMA)
    }

    @Test
    fun migrate_v1ToV2_addsEntryBodyFontSizeColumn() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FEED_SCHEMA_V16)
            conn.execSQL(ENTRY_SCHEMA_V8)
            conn.execSQL(LINK_SCHEMA_V7)

            val v1Schema = """
                CREATE TABLE conf (
                    backend TEXT,
                    miniflux_url TEXT,
                    miniflux_token TEXT,
                    minifluxIncrementalSyncTimestamp TEXT,
                    show_preview_images INTEGER NOT NULL,
                    crop_preview_images INTEGER NOT NULL,
                    sync_on_startup INTEGER NOT NULL,
                    sync_in_background INTEGER NOT NULL,
                    background_sync_interval_millis INTEGER NOT NULL,
                    use_built_in_browser INTEGER NOT NULL,
                    show_preview_text INTEGER NOT NULL
                ) STRICT;
            """.trimIndent()
            conn.execSQL(v1Schema)

            conn.prepare(
                """
                INSERT INTO conf (
                    show_preview_images, crop_preview_images, sync_on_startup,
                    sync_in_background, background_sync_interval_millis,
                    use_built_in_browser, show_preview_text
                ) VALUES (1, 1, 1, 1, 10800000, 1, 1);
                """.trimIndent()
            ).use { stmt ->
                stmt.step()
            }

            conn.execSQL("PRAGMA user_version=1;")
        }

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        val conf = db.conf.select()
        assertEquals(16, conf.entryBodyFontSize)
        assertTrue(conf.showPreviewImages)
        assertTrue(conf.syncInBackground)
        assertEquals(10800000L, conf.backgroundSyncIntervalMillis)
    }

    @Test
    fun migrate_v0ToV2_setsDefaultEntryBodyFontSize() = runBlocking<Unit> {
        val db = Database(BundledSQLiteDriver(), dbFile.absolutePath)
        db.connect()

        val conf = db.conf.select()
        assertEquals(16, conf.entryBodyFontSize)
    }

    @Test
    fun migrate_v2ToV3_addsShowAuthorNameColumn() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FEED_SCHEMA_V16)
            conn.execSQL(ENTRY_SCHEMA_V8)
            conn.execSQL(LINK_SCHEMA_V7)

            val v2Schema = """
                CREATE TABLE conf (
                    backend TEXT,
                    miniflux_url TEXT,
                    miniflux_token TEXT,
                    minifluxIncrementalSyncTimestamp TEXT,
                    show_preview_images INTEGER NOT NULL,
                    crop_preview_images INTEGER NOT NULL,
                    sync_on_startup INTEGER NOT NULL,
                    sync_in_background INTEGER NOT NULL,
                    background_sync_interval_millis INTEGER NOT NULL,
                    use_built_in_browser INTEGER NOT NULL,
                    show_preview_text INTEGER NOT NULL,
                    entry_body_font_size INTEGER NOT NULL
                ) STRICT;
            """.trimIndent()
            conn.execSQL(v2Schema)

            conn.prepare(
                """
                INSERT INTO conf (
                    show_preview_images, crop_preview_images, sync_on_startup,
                    sync_in_background, background_sync_interval_millis,
                    use_built_in_browser, show_preview_text, entry_body_font_size
                ) VALUES (1, 1, 1, 1, 10800000, 1, 1, 16);
                """.trimIndent()
            ).use { stmt ->
                stmt.step()
            }

            conn.execSQL("PRAGMA user_version=2;")
        }

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        val conf = db.conf.select()
        assertEquals(16, conf.entryBodyFontSize)
        assertEquals(false, conf.showAuthorName)

        db.conf.update { it.copy(showAuthorName = true) }
        assertEquals(true, db.conf.select().showAuthorName)
    }

    @Test
    fun migrate_v3ToV4_addsUseBuiltInAudioPlayerColumn() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FEED_SCHEMA_V16)
            conn.execSQL(ENTRY_SCHEMA_V8)
            conn.execSQL(LINK_SCHEMA_V7)

            val v3Schema = """
                CREATE TABLE conf (
                    backend TEXT,
                    miniflux_url TEXT,
                    miniflux_token TEXT,
                    minifluxIncrementalSyncTimestamp TEXT,
                    show_preview_images INTEGER NOT NULL,
                    crop_preview_images INTEGER NOT NULL,
                    sync_on_startup INTEGER NOT NULL,
                    sync_in_background INTEGER NOT NULL,
                    background_sync_interval_millis INTEGER NOT NULL,
                    use_built_in_browser INTEGER NOT NULL,
                    show_preview_text INTEGER NOT NULL,
                    entry_body_font_size INTEGER NOT NULL,
                    show_author_name INTEGER NOT NULL DEFAULT 0
                ) STRICT;
            """.trimIndent()
            conn.execSQL(v3Schema)

            conn.prepare(
                """
                INSERT INTO conf (
                    show_preview_images, crop_preview_images, sync_on_startup,
                    sync_in_background, background_sync_interval_millis,
                    use_built_in_browser, show_preview_text, entry_body_font_size,
                    show_author_name
                ) VALUES (1, 1, 1, 1, 10800000, 1, 1, 16, 0);
                """.trimIndent()
            ).use { stmt ->
                stmt.step()
            }

            conn.execSQL("PRAGMA user_version=3;")
        }

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        val conf = db.conf.select()
        assertEquals(false, conf.useBuiltInAudioPlayer)

        db.conf.update { it.copy(useBuiltInAudioPlayer = true) }
        assertEquals(true, db.conf.select().useBuiltInAudioPlayer)
    }

    @Test
    fun migrate_v4ToV5_createsTagAndFeedTagTables() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FEED_SCHEMA_V16)
            conn.execSQL(ENTRY_SCHEMA_V8)
            conn.execSQL(LINK_SCHEMA_V7)

            val v4Schema = """
                CREATE TABLE conf (
                    backend TEXT,
                    miniflux_url TEXT,
                    miniflux_token TEXT,
                    minifluxIncrementalSyncTimestamp TEXT,
                    show_preview_images INTEGER NOT NULL,
                    crop_preview_images INTEGER NOT NULL,
                    sync_on_startup INTEGER NOT NULL,
                    sync_in_background INTEGER NOT NULL,
                    background_sync_interval_millis INTEGER NOT NULL,
                    use_built_in_browser INTEGER NOT NULL,
                    show_preview_text INTEGER NOT NULL,
                    entry_body_font_size INTEGER NOT NULL,
                    show_author_name INTEGER NOT NULL DEFAULT 0,
                    use_built_in_audio_player INTEGER NOT NULL DEFAULT 0
                ) STRICT;
            """.trimIndent()
            conn.execSQL(v4Schema)

            conn.execSQL("PRAGMA user_version=4;")
        }

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        assertTrue(db.tag.selectAll().isEmpty())
        assertTrue(db.feedTag.selectTagIdsByFeedId("anything").isEmpty())

        val tag = TagTable.Tag(
            id = "t1",
            name = "Tech",
            extSource = TagTable.Source.Embedded,
            extMinifluxId = null,
        )
        db.tag.insertOrReplace(tag)
        db.feed.insertOrReplace(
            FeedTable.Feed(
                id = "f1",
                title = "Feed",
                extOpenEntriesInBrowser = null,
                extShowPreviewImages = null,
            )
        )
        db.feedTag.insert(feedId = "f1", tagId = "t1")

        assertEquals(listOf(tag), db.tag.selectAll())
        assertEquals(listOf("t1"), db.feedTag.selectTagIdsByFeedId("f1"))
    }

    @Test
    fun migrate_v0ToV5_createsTagAndFeedTagTables() = runBlocking<Unit> {
        val db = Database(BundledSQLiteDriver(), dbFile.absolutePath)
        db.connect()
        assertTrue(db.tag.selectAll().isEmpty())
        assertTrue(db.feedTag.selectTagIdsByFeedId("anything").isEmpty())
    }

    @Test
    fun migrate_v5ToV6_addsShowTagsTabColumn() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FEED_SCHEMA_V16)
            conn.execSQL(ENTRY_SCHEMA_V8)
            conn.execSQL(LINK_SCHEMA_V7)
            conn.tagTablesFromV5()

            val v5Schema = """
                CREATE TABLE conf (
                    backend TEXT,
                    miniflux_url TEXT,
                    miniflux_token TEXT,
                    minifluxIncrementalSyncTimestamp TEXT,
                    show_preview_images INTEGER NOT NULL,
                    crop_preview_images INTEGER NOT NULL,
                    sync_on_startup INTEGER NOT NULL,
                    sync_in_background INTEGER NOT NULL,
                    background_sync_interval_millis INTEGER NOT NULL,
                    use_built_in_browser INTEGER NOT NULL,
                    show_preview_text INTEGER NOT NULL,
                    entry_body_font_size INTEGER NOT NULL,
                    show_author_name INTEGER NOT NULL DEFAULT 0,
                    use_built_in_audio_player INTEGER NOT NULL DEFAULT 0
                ) STRICT;
            """.trimIndent()
            conn.execSQL(v5Schema)

            conn.prepare(
                """
                INSERT INTO conf (
                    show_preview_images, crop_preview_images, sync_on_startup,
                    sync_in_background, background_sync_interval_millis,
                    use_built_in_browser, show_preview_text, entry_body_font_size,
                    show_author_name, use_built_in_audio_player
                ) VALUES (1, 1, 1, 1, 10800000, 1, 1, 16, 0, 0);
                """.trimIndent()
            ).use { stmt ->
                stmt.step()
            }

            conn.execSQL("PRAGMA user_version=5;")
        }

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        val conf = db.conf.select()
        assertEquals(false, conf.showTagsTab)

        db.conf.update { it.copy(showTagsTab = true) }
        assertEquals(true, db.conf.select().showTagsTab)
    }

    @Test
    fun migrate_v6ToV7_addsShowPodcastsTabColumn() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FEED_SCHEMA_V16)
            conn.execSQL(ENTRY_SCHEMA_V8)
            conn.execSQL(TagTable.SCHEMA)
            conn.execSQL(FeedTagTable.SCHEMA)
            conn.execSQL(LINK_SCHEMA_V7)

            val v6Schema = """
                CREATE TABLE conf (
                    backend TEXT,
                    miniflux_url TEXT,
                    miniflux_token TEXT,
                    minifluxIncrementalSyncTimestamp TEXT,
                    show_preview_images INTEGER NOT NULL,
                    crop_preview_images INTEGER NOT NULL,
                    sync_on_startup INTEGER NOT NULL,
                    sync_in_background INTEGER NOT NULL,
                    background_sync_interval_millis INTEGER NOT NULL,
                    use_built_in_browser INTEGER NOT NULL,
                    show_preview_text INTEGER NOT NULL,
                    entry_body_font_size INTEGER NOT NULL,
                    show_author_name INTEGER NOT NULL DEFAULT 0,
                    use_built_in_audio_player INTEGER NOT NULL DEFAULT 0,
                    show_tags_tab INTEGER NOT NULL DEFAULT 0
                ) STRICT;
            """.trimIndent()
            conn.execSQL(v6Schema)

            conn.prepare(
                """
                INSERT INTO conf (
                    show_preview_images, crop_preview_images, sync_on_startup,
                    sync_in_background, background_sync_interval_millis,
                    use_built_in_browser, show_preview_text, entry_body_font_size,
                    show_author_name, use_built_in_audio_player, show_tags_tab
                ) VALUES (1, 1, 1, 1, 10800000, 1, 1, 16, 0, 0, 0);
                """.trimIndent()
            ).use { stmt ->
                stmt.step()
            }

            conn.execSQL("PRAGMA user_version=6;")
        }

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        val conf = db.conf.select()
        assertEquals(false, conf.showPodcastsTab)

        db.conf.update { it.copy(showPodcastsTab = true) }
        assertEquals(true, db.conf.select().showPodcastsTab)
    }

    @Test
    fun migrate_v7ToV8_addsExtPlayedColumns() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FEED_SCHEMA_V16)
            conn.execSQL(ENTRY_SCHEMA_V8)
            conn.execSQL(LINK_SCHEMA_V7)
            conn.tagTablesFromV5()
            conn.execSQL(confSchemaV7)

            // The link needs its feed: the v22→v23 rebuild drops links whose
            // owner is missing (they could not have been written through the
            // app, which always runs with foreign keys on), and this fixture
            // would otherwise lose the row it is about to assert on.
            conn.execSQL("INSERT INTO feed (id, title) VALUES ('f1', 'Feed');")

            conn.prepare(
                """
                INSERT INTO link (
                    feed_id, href, rel, type, hreflang, title, length,
                    ext_enclosure_download_progress, ext_cache_uri
                ) VALUES (
                    'f1', 'https://example.com/a.mp3', 'Enclosure', 'audio/mpeg',
                    null, null, null, 1.0, '/cache/a.mp3'
                );
                """.trimIndent()
            ).use { stmt ->
                stmt.step()
            }

            conn.execSQL("PRAGMA user_version=7;")
        }

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        // The row survives the migration with its download state intact, and
        // the new played defaults to 0 so existing enclosures don't suddenly
        // look played. The repo-side helper should also accept the
        // corresponding update so the badge can flip once the user listens.
        val link = db.link.selectByFeedId("f1").single()
        assertEquals(1.0, link.extEnclosureDownloadProgress)
        assertEquals(false, link.extPlayed)
        assertEquals(null, link.extPlayedAt)

        db.link.updatePlayedAndPlayedAt(link.id!!, played = true, playedAt = null)
        val played = db.link.selectByFeedId("f1").single()
        assertEquals(true, played.extPlayed)
        assertEquals(null, played.extPlayedAt)
    }

    @Test
    fun migrate_v8ToV9_addsExtOgLogColumn() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FEED_SCHEMA_V16)
            conn.execSQL(ENTRY_SCHEMA_V8)
            conn.execSQL(LINK_SCHEMA_V8)
            conn.tagTablesFromV5()
            conn.execSQL(confSchemaV7)

            conn.execSQL("PRAGMA user_version=8;")
        }

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        // No fetcher has touched this entry yet, so the column defaults to
        // an empty array of { timestamp, message } objects.
        val inserted = db.entry.insertOrReplace()
        val reloaded = db.entry.selectById(inserted.id)!!
        assertEquals("[]", reloaded.extOpenGraphImageLog)

        db.entry.updateOgLog(
            extOgLog = """[{"timestamp":"2026-08-28T10:00:00Z","message":"hello"}]""",
            id = inserted.id,
        )
        val updated = db.entry.selectById(inserted.id)!!
        assertEquals(
            """[{"timestamp":"2026-08-28T10:00:00Z","message":"hello"}]""",
            updated.extOpenGraphImageLog,
        )
    }

    @Test
    fun migrate_v9ToV10_addsEntriesViewColumn() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FEED_SCHEMA_V16)
            conn.execSQL(ENTRY_SCHEMA_V8)
            // A real v9 database has the ext_og_log column added by v8→v9.
            conn.execSQL("ALTER TABLE entry ADD COLUMN ext_og_log TEXT NOT NULL DEFAULT '[]';")
            conn.execSQL(LINK_SCHEMA_V8)
            conn.execSQL(TagTable.SCHEMA)
            conn.execSQL(FeedTagTable.SCHEMA)

            val v9Schema = """
                CREATE TABLE conf (
                    backend TEXT,
                    miniflux_url TEXT,
                    miniflux_token TEXT,
                    minifluxIncrementalSyncTimestamp TEXT,
                    show_preview_images INTEGER NOT NULL,
                    crop_preview_images INTEGER NOT NULL,
                    sync_on_startup INTEGER NOT NULL,
                    sync_in_background INTEGER NOT NULL,
                    background_sync_interval_millis INTEGER NOT NULL,
                    use_built_in_browser INTEGER NOT NULL,
                    show_preview_text INTEGER NOT NULL,
                    entry_body_font_size INTEGER NOT NULL,
                    show_author_name INTEGER NOT NULL DEFAULT 0,
                    use_built_in_audio_player INTEGER NOT NULL DEFAULT 0,
                    show_tags_tab INTEGER NOT NULL DEFAULT 0,
                    show_podcasts_tab INTEGER NOT NULL DEFAULT 0
                ) STRICT;
            """.trimIndent()
            conn.execSQL(v9Schema)

            conn.prepare(
                """
                INSERT INTO conf (
                    show_preview_images, crop_preview_images, sync_on_startup,
                    sync_in_background, background_sync_interval_millis,
                    use_built_in_browser, show_preview_text, entry_body_font_size,
                    show_author_name, use_built_in_audio_player, show_tags_tab,
                    show_podcasts_tab
                ) VALUES (1, 1, 1, 1, 10800000, 1, 1, 16, 0, 0, 0, 0);
                """.trimIndent()
            ).use { stmt ->
                stmt.step()
            }

            conn.execSQL("PRAGMA user_version=9;")
        }

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        // The added column lands on the product default (cards).
        assertEquals(ConfTable.EntriesView.Cards, db.conf.select().entriesView)

        db.conf.update { it.copy(entriesView = ConfTable.EntriesView.List) }
        assertEquals(ConfTable.EntriesView.List, db.conf.select().entriesView)
    }

    @Test
    fun migrate_v10ToV11_resetsOgCheckedForLinkRace() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FEED_SCHEMA_V16)
            conn.execSQL(ENTRY_SCHEMA_V11)
            conn.execSQL(LinkTable.SCHEMA)
            conn.execSQL(CONF_SCHEMA_V12)
            conn.execSQL(TagTable.SCHEMA)
            conn.execSQL(FeedTagTable.SCHEMA)
            conn.execSQL("PRAGMA user_version=10;")

            FeedTable(conn).insertOrReplace(
                FeedTable.Feed(
                    id = "feed-1",
                    title = "Feed",
                    extOpenEntriesInBrowser = null,
                    extShowPreviewImages = true,
                )
            )

            // Poisoned by the sync race: no link yet when checked, so the
            // fetcher gave up and the URL stayed empty.
            insertEntryV11(
                conn,
                id = "poisoned",
                url = "",
                log = "[{\"message\":\"No HTML alternate link found, marking as checked\"}]",
            )
            // Legitimately checked: the article has no og:image. Must stay
            // checked so it is not fetched forever.
            insertEntryV11(
                conn,
                id = "no-image",
                url = "",
                log = "[{\"message\":\"No og:image meta tag found, marking as checked\"}]",
            )
        }

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        assertTrue(
            "link-race entries are re-queued so the fetcher can retry",
            db.entry.selectById("poisoned")?.extOpenGraphImageChecked == false,
        )
        assertTrue(
            "entries with no og:image stay terminally checked",
            db.entry.selectById("no-image")?.extOpenGraphImageChecked == true,
        )
    }

    @Test
    fun migrate_v11ToV12_dropsOgImageDimensionColumns() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FEED_SCHEMA_V16)
            conn.execSQL(ENTRY_SCHEMA_V11)
            conn.execSQL(LinkTable.SCHEMA)
            conn.execSQL(CONF_SCHEMA_V12)
            conn.execSQL(TagTable.SCHEMA)
            conn.execSQL(FeedTagTable.SCHEMA)
            conn.execSQL("PRAGMA user_version=11;")

            insertEntryV11(
                conn,
                id = "entry-1",
                url = "https://example.com/og.png",
                log = "[]",
            )
        }

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        // The row and its OG URL survive the drop.
        assertEquals(
            "https://example.com/og.png",
            db.entry.selectById("entry-1")?.extOpenGraphImageUrl,
        )
        db.close()

        // The dimension columns are gone.
        driver.open(dbFile.absolutePath).use { conn ->
            val names = mutableListOf<String>()
            conn.prepare("SELECT name FROM pragma_table_info('entry');").use { stmt ->
                while (stmt.step()) names.add(stmt.getText(0))
            }
            assertTrue("ext_og_image_width is dropped", "ext_og_image_width" !in names)
            assertTrue("ext_og_image_height is dropped", "ext_og_image_height" !in names)
        }
    }

    @Test
    fun migrate_v12ToV13_addsLanguageColumn() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FEED_SCHEMA_V16)
            conn.execSQL(EntryTable.SCHEMA)
            conn.execSQL(LinkTable.SCHEMA)
            conn.execSQL(CONF_SCHEMA_V12)
            conn.execSQL(TagTable.SCHEMA)
            conn.execSQL(FeedTagTable.SCHEMA)
            conn.execSQL("PRAGMA user_version=12;")
        }

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        // The added column lands on the default: follow the system locale.
        assertNull(db.conf.select().language)

        db.conf.update { it.copy(language = "ru") }
        assertEquals("ru", db.conf.select().language)
    }

    @Test
    fun migrate_v13ToV14_addsSyncAndPruneTimestamps() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FEED_SCHEMA_V16)
            conn.execSQL(EntryTable.SCHEMA)
            conn.execSQL(LinkTable.SCHEMA)
            conn.execSQL(CONF_SCHEMA_V13)
            conn.execSQL(TagTable.SCHEMA)
            conn.execSQL(FeedTagTable.SCHEMA)
            conn.execSQL("PRAGMA user_version=13;")
        }

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        // Both new columns land empty; the first successful sync fills them.
        assertNull(db.conf.select().lastSyncAt)
        assertNull(db.conf.select().lastPruneAt)

        db.conf.update {
            it.copy(
                lastSyncAt = "2026-11-12T05:00:00Z",
                lastPruneAt = "2026-11-12T05:01:00Z",
            )
        }
        assertEquals("2026-11-12T05:00:00Z", db.conf.select().lastSyncAt)
        assertEquals("2026-11-12T05:01:00Z", db.conf.select().lastPruneAt)
    }

    /**
     * v15 is a perf migration: the feeds screen and the Unread tab filter on
     * `ext_read`, and without this index every one of those queries scanned the
     * whole entry table.
     */
    @Test
    fun migrate_v14ToV15_addsTheUnreadIndex() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FEED_SCHEMA_V16)
            conn.execSQL(EntryTable.SCHEMA)
            conn.execSQL(LinkTable.SCHEMA)
            conn.confSchemaBeforeV19()
            conn.execSQL(TagTable.SCHEMA)
            conn.execSQL(FeedTagTable.SCHEMA)
            // v14's schema is exactly this, minus the index v15 adds.
            conn.execSQL("PRAGMA user_version=14;")
        }

        assertEquals(0, countIndexes("index_entry_unread_by_feed"))

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        assertEquals(1, countIndexes("index_entry_unread_by_feed"))
    }

    /**
     * v16 indexes the entry lists: they filter on the two flags and sort by
     * `published`, so the index supplies the rows already ordered.
     */
    @Test
    fun migrate_v15ToV16_addsTheUnreadListIndex() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FEED_SCHEMA_V16)
            conn.execSQL(EntryTable.SCHEMA)
            conn.execSQL(LinkTable.SCHEMA)
            conn.confSchemaBeforeV19()
            conn.execSQL(TagTable.SCHEMA)
            conn.execSQL(FeedTagTable.SCHEMA)
            // v15's schema is exactly this, plus the unread-by-feed index.
            conn.execSQL(EntryTable.UNREAD_INDEX)
            conn.execSQL("PRAGMA user_version=15;")
        }

        assertEquals(0, countIndexes("index_entry_unread_list"))

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        assertEquals(1, countIndexes("index_entry_unread_list"))
        // The v15 index is still there.
        assertEquals(1, countIndexes("index_entry_unread_by_feed"))
    }

    /**
     * v17 removes the blocked-words experiment: the setting was stored and
     * exported but never filtered anything.
     */
    @Test
    fun migrate_v16ToV17_dropsTheBlockedWordsColumn() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FEED_SCHEMA_V16)
            conn.execSQL(EntryTable.SCHEMA)
            conn.execSQL(LinkTable.SCHEMA)
            conn.confSchemaBeforeV19()
            conn.execSQL(TagTable.SCHEMA)
            conn.execSQL(FeedTagTable.SCHEMA)
            conn.execSQL(EntryTable.UNREAD_INDEX)
            conn.execSQL(EntryTable.UNREAD_LIST_INDEX)
            conn.execSQL("PRAGMA user_version=16;")

            // The row must survive the DROP COLUMN.
            conn.prepare(
                "INSERT INTO feed (id, title, ext_open_entries_in_browser, ext_blocked_words, ext_show_preview_images) VALUES (?, ?, ?, ?, ?);",
            ).use { stmt ->
                stmt.bindText(1, "feed-1")
                stmt.bindText(2, "Kept feed")
                stmt.bindNull(3)
                stmt.bindText(4, "spam")
                stmt.bindText(5, "1")
                stmt.step()
            }
        }

        assertTrue(hasColumn("feed", "ext_blocked_words"))

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        assertFalse(hasColumn("feed", "ext_blocked_words"))
        val feed = db.feed.selectById("feed-1")!!
        assertEquals("Kept feed", feed.title)
        assertEquals(true, feed.extShowPreviewImages)
    }

    /**
     * v18 re-keys embedded RSS feeds from the channel's site link to the feed
     * document URL (their self link), so two feeds sharing a site link no
     * longer collide. Miniflux feeds keep their numeric ids.
     */
    @Test
    fun migrate_v17ToV18_rekeysEmbeddedFeedsByTheirSelfLink() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FeedTable.SCHEMA)
            conn.execSQL(EntryTable.SCHEMA)
            conn.execSQL(LinkTable.SCHEMA)
            conn.confSchemaBeforeV19()
            conn.execSQL(TagTable.SCHEMA)
            conn.execSQL(FeedTagTable.SCHEMA)
            conn.execSQL(EntryTable.UNREAD_INDEX)
            conn.execSQL(EntryTable.UNREAD_LIST_INDEX)
            conn.execSQL("PRAGMA user_version=17;")

            val oldFeedId = "https://example.com/"
            val selfHref = "https://example.com/feed.xml"
            FeedTable(conn).insertOrReplace(
                FeedTable.Feed(
                    id = oldFeedId,
                    title = "Example",
                    extOpenEntriesInBrowser = true,
                    extShowPreviewImages = false,
                ),
            )
            LinkTable(conn).insertForFeed(
                oldFeedId,
                listOf(
                    migrationLink(oldFeedId, selfHref, AtomLinkRel.Self),
                    migrationLink(oldFeedId, oldFeedId, AtomLinkRel.Alternate),
                ),
            )

            val tag = TagTable.Tag(
                id = "t1",
                name = "Tech",
                extSource = TagTable.Source.Embedded,
                extMinifluxId = null,
            )
            TagTable(conn).insertOrReplace(tag)
            FeedTagTable(conn).insert(oldFeedId, tag.id)
            EntryTable(conn).insertOrReplace(
                listOf(migrationEntry(id = "entry-1", feedId = oldFeedId)),
            )

            // A Miniflux feed has a numeric id and must not be re-keyed.
            FeedTable(conn).insertOrReplace(
                FeedTable.Feed(
                    id = "7",
                    title = "Miniflux feed",
                    extOpenEntriesInBrowser = null,
                    extShowPreviewImages = null,
                ),
            )
            LinkTable(conn).insertForFeed(
                "7",
                listOf(migrationLink("7", "https://reader.example.com/feed.xml", AtomLinkRel.Self)),
            )
        }

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        val newFeedId = "https://example.com/feed.xml"
        assertNull(db.feed.selectById("https://example.com/"))
        val migrated = db.feed.selectById(newFeedId)!!
        assertEquals("Example", migrated.title)
        assertEquals(true, migrated.extOpenEntriesInBrowser)
        assertEquals(false, migrated.extShowPreviewImages)

        assertEquals(newFeedId, db.entry.selectById("entry-1")!!.feedId)
        assertEquals(2, db.link.selectByFeedId(newFeedId).size)
        assertEquals(listOf("t1"), db.feedTag.selectTagIdsByFeedId(newFeedId))

        assertEquals("7", db.feed.selectById("7")!!.id)
        assertEquals("7", db.link.selectByFeedId("7").single().feedId)
    }

    /**
     * A `Self` link that cannot serve as an identity — a relative `href`, or
     * any non-HTTP scheme — must not claim the feed before a later, valid
     * `Self` link is considered. The scan is ordered by link id, so the first
     * row is the only one the migration used to look at; rejecting it there
     * left the feed keyed by its old site link.
     */
    @Test
    fun migrate_v17ToV18_usesTheFirstValidSelfLinkNotJustTheFirstOne() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        val oldFeedId = "https://example.com/"
        val validSelfHref = "https://example.com/feed.xml"
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FeedTable.SCHEMA)
            conn.execSQL(EntryTable.SCHEMA)
            conn.execSQL(LinkTable.SCHEMA)
            conn.confSchemaBeforeV19()
            conn.execSQL(TagTable.SCHEMA)
            conn.execSQL(FeedTagTable.SCHEMA)
            conn.execSQL(EntryTable.UNREAD_INDEX)
            conn.execSQL(EntryTable.UNREAD_LIST_INDEX)
            conn.execSQL("PRAGMA user_version=17;")

            FeedTable(conn).insertOrReplace(
                FeedTable.Feed(
                    id = oldFeedId,
                    title = "Example",
                    extOpenEntriesInBrowser = true,
                    extShowPreviewImages = null,
                ),
            )
            LinkTable(conn).insertForFeed(
                oldFeedId,
                listOf(
                    // Relative, so `toUrlOrNull()` rejects it as a feed id, and
                    // it holds the lowest link id — the row the migration sees
                    // first.
                    migrationLink(oldFeedId, "/feed.xml", AtomLinkRel.Self),
                    migrationLink(oldFeedId, validSelfHref, AtomLinkRel.Self),
                    migrationLink(oldFeedId, oldFeedId, AtomLinkRel.Alternate),
                ),
            )
            EntryTable(conn).insertOrReplace(
                listOf(migrationEntry(id = "entry-1", feedId = oldFeedId)),
            )
        }

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        assertNull(db.feed.selectById(oldFeedId))
        val migrated = db.feed.selectById(validSelfHref)!!
        assertEquals("Example", migrated.title)
        assertEquals(true, migrated.extOpenEntriesInBrowser)
        assertEquals(validSelfHref, db.entry.selectById("entry-1")!!.feedId)
        assertEquals(3, db.link.selectByFeedId(validSelfHref).size)
    }

    /**
     * v19 adds the per-user DeepSeek key that the reader's experimental AI
     * actions spend. Null until one is entered, which is also what keeps those
     * actions hidden.
     */
    @Test
    fun migrate_v18ToV19_addsTheApiKeyColumn() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FeedTable.SCHEMA)
            conn.execSQL(EntryTable.SCHEMA)
            conn.execSQL(LinkTable.SCHEMA)
            conn.confSchemaBeforeV19()
            conn.execSQL(TagTable.SCHEMA)
            conn.execSQL(FeedTagTable.SCHEMA)
            conn.execSQL(EntryTable.UNREAD_INDEX)
            conn.execSQL(EntryTable.UNREAD_LIST_INDEX)
            conn.execSQL("PRAGMA user_version=18;")
        }

        assertFalse(hasColumn("conf", "deepseek_api_key"))

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        assertTrue(hasColumn("conf", "deepseek_api_key"))
        assertNull(db.conf.select().deepSeekApiKey)
        db.conf.update { it.copy(deepSeekApiKey = "sk-test") }
        assertEquals("sk-test", db.conf.select().deepSeekApiKey)
    }

    @Test
    fun migrate_v19ToV20_addsThePerFeedIndex() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FeedTable.SCHEMA)
            conn.execSQL(EntryTable.SCHEMA)
            conn.execSQL(LinkTable.SCHEMA)
            conn.execSQL(ConfTable.SCHEMA)
            // The v19 shape predates the singleton column.
            conn.execSQL("ALTER TABLE conf DROP COLUMN id;")
            conn.execSQL(TagTable.SCHEMA)
            conn.execSQL(FeedTagTable.SCHEMA)
            conn.execSQL(EntryTable.UNREAD_INDEX)
            conn.execSQL(EntryTable.UNREAD_LIST_INDEX)
            conn.execSQL("PRAGMA user_version=19;")
        }

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        assertEquals(1, countIndexes("index_entry_by_feed"))
        assertEquals(Database.SCHEMA_VERSION, db.readStats().version)
    }

    /**
     * `conf` is a singleton in intent, but older builds could append a second
     * row. The migration keeps the oldest one, adds the column the unique index
     * needs, and from then on a `select` cannot shadow the live configuration.
     */
    @Test
    fun migrate_v20ToV21_makesConfASingleton() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FeedTable.SCHEMA)
            conn.execSQL(EntryTable.SCHEMA)
            conn.execSQL(LinkTable.SCHEMA)
            conn.execSQL(ConfTable.SCHEMA)
            conn.execSQL("ALTER TABLE conf DROP COLUMN id;")
            conn.execSQL(TagTable.SCHEMA)
            conn.execSQL(FeedTagTable.SCHEMA)
            conn.execSQL(EntryTable.FEED_INDEX)
            conn.execSQL(EntryTable.UNREAD_INDEX)
            conn.execSQL(EntryTable.UNREAD_LIST_INDEX)

            // Two settings rows, the way a buggy insert could have left them.
            conn.execSQL(
                """
                INSERT INTO conf (
                    backend, show_preview_images, crop_preview_images, sync_on_startup,
                    sync_in_background, background_sync_interval_millis,
                    use_built_in_browser, show_preview_text, entry_body_font_size
                ) VALUES ('embedded', 1, 1, 1, 1, 10800000, 1, 1, 16);
                """.trimIndent()
            )
            conn.execSQL(
                """
                INSERT INTO conf (
                    backend, show_preview_images, crop_preview_images, sync_on_startup,
                    sync_in_background, background_sync_interval_millis,
                    use_built_in_browser, show_preview_text, entry_body_font_size
                ) VALUES ('miniflux', 0, 0, 0, 0, 3600000, 0, 0, 20);
                """.trimIndent()
            )
            conn.execSQL("PRAGMA user_version=20;")
        }

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        assertEquals(1, countIndexes("index_conf_singleton"))
        assertEquals(1L, db.readStats().tables.first { it.name == "conf" }.rowCount)
        // The oldest row is the one the reader actually saw; it wins.
        assertEquals(ConfTable.Backend.Embedded, db.conf.select().backend)
        assertEquals(Database.SCHEMA_VERSION, db.readStats().version)
    }

    /**
     * v23 makes `link.rel` `NOT NULL`. SQLite skips NULLs in a UNIQUE index,
     * so until then the same link could be stored twice and
     * `ON CONFLICT(feed_id, href, rel)` never matched for a rel-less row.
     *
     * The rebuild has to repair what the old constraint allowed: the duplicate
     * pair collapses to its oldest row, historical NULLs become the empty rel
     * (which matches no `rel = '...'` predicate), a row that already used the
     * empty rel is kept over a NULL twin, and a link whose owner is gone is
     * dropped rather than aborting the foreign key check.
     */
    @Test
    fun migrate_v22ToV23_makesLinkRelNotNull() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FeedTable.SCHEMA)
            conn.execSQL(EntryTable.SCHEMA)
            conn.execSQL(LINK_SCHEMA_V8)
            conn.execSQL(ConfTable.SCHEMA)
            conn.execSQL(TagTable.SCHEMA)
            conn.execSQL(FeedTagTable.SCHEMA)
            conn.execSQL(EntryTable.FEED_INDEX)
            conn.execSQL(EntryTable.UNREAD_INDEX)
            conn.execSQL(EntryTable.UNREAD_LIST_INDEX)
            conn.execSQL(EntryTable.UNSYNCED_READ_INDEX)
            conn.execSQL(EntryTable.UNSYNCED_BOOKMARK_INDEX)
            conn.execSQL(EntryTable.OG_IMAGE_PENDING_INDEX)
            conn.execSQL(EntryTable.OG_IMAGE_FETCHED_AT_INDEX)
            conn.execSQL(ConfTable.SINGLETON_INDEX)
            conn.execSQL(FeedTagTable.TAG_INDEX)

            conn.execSQL("INSERT INTO feed (id, title) VALUES ('f1', 'Feed');")
            EntryTable(conn).insertOrReplace(listOf(migrationEntry(id = "e1", feedId = "f1")))

            conn.execSQL(
                """
                INSERT INTO link (href, rel, entry_id, ext_played) VALUES
                    ('https://example.com/a', NULL, 'e1', 1),
                    ('https://example.com/a', NULL, 'e1', 1),
                    ('https://example.com/a', '',   'e1', 0),
                    ('https://example.com/b', NULL, 'e1', 0),
                    ('https://example.com/c', NULL, 'gone', 0);
                """.trimIndent()
            )
            conn.execSQL("INSERT INTO link (href, rel, feed_id) VALUES ('https://example.com/feed.xml', 'Self', 'f1');")

            conn.execSQL("PRAGMA user_version=22;")
        }

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        // The duplicate pair keeps its oldest row, which carried the played
        // flag; the empty-rel twin and the orphan are gone.
        val entryLinks = db.link.selectByEntryId("e1")
        assertEquals(
            listOf("https://example.com/a", "https://example.com/b"),
            entryLinks.map { it.href },
        )
        assertEquals(true, entryLinks.first().extPlayed)
        assertEquals(
            listOf(AtomLinkRel.Custom(""), AtomLinkRel.Custom("")),
            entryLinks.map { it.rel },
        )
        assertEquals(AtomLinkRel.Self, db.link.selectByFeedId("f1").single().rel)

        // And the column now rejects what the model no longer produces.
        BundledSQLiteDriver().open(dbFile.absolutePath).use { conn ->
            val nullRel = runCatching {
                conn.execSQL("INSERT INTO link (href, rel, entry_id) VALUES ('x', NULL, 'e1');")
            }
            assertTrue("rel must be NOT NULL after the rebuild", nullRel.isFailure)
            val duplicate = runCatching {
                conn.execSQL(
                    "INSERT INTO link (href, rel, entry_id) VALUES ('https://example.com/a', '', 'e1');",
                )
            }
            assertTrue("the rebuilt unique index must see empty rels", duplicate.isFailure)
        }
    }

    /**
     * v24 gives every stored instant a fixed nine-digit fraction.
     *
     * Until then the width followed `Instant.toString`, which omits the
     * fraction when the nanosecond field is zero. The lists and the OG-image
     * poll compare those columns as text, where the shorter form sorts after
     * the wider one — so the later `…:09.123Z` came out *before* `…:09Z`, and
     * a preview fetched at `…:09.5Z` was not counted as newer than `…:09Z`.
     */
    @Test
    fun migrate_v23ToV24_normalisesStoredInstantText() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FeedTable.SCHEMA)
            conn.execSQL(EntryTable.SCHEMA)
            conn.execSQL(LinkTable.SCHEMA)
            conn.execSQL(ConfTable.SCHEMA)
            conn.execSQL(TagTable.SCHEMA)
            conn.execSQL(FeedTagTable.SCHEMA)
            conn.execSQL(ConfTable.SINGLETON_INDEX)

            conn.execSQL("INSERT INTO feed (id, title) VALUES ('f1', 'Feed');")
            conn.execSQL(
                """
                INSERT INTO entry (
                    content_type, content_src, content_text, summary, id, feed_id,
                    title, published, updated, author_name, ext_read,
                    ext_read_synced, ext_bookmarked, ext_bookmarked_synced,
                    ext_comments_url, ext_og_image_checked, ext_og_image_url,
                    ext_og_image_fetched_at, ext_og_log
                ) VALUES
                    ('', '', '', '', 'whole', 'f1', 'Whole',
                     '2026-01-01T00:00:09Z', '2026-01-01T00:00:09Z', '',
                     0, 1, 0, 1, '', 1, '', '', '[]'),
                    ('', '', '', '', 'fraction', 'f1', 'Fraction',
                     '2026-01-01T00:00:09.123Z', '2026-01-01T00:00:09.123Z', '',
                     0, 1, 0, 1, '', 1, 'https://example.com/img.png',
                     '2026-01-01T00:00:09.5Z', '[]');
                """.trimIndent()
            )
            conn.execSQL(
                "INSERT INTO link (href, rel, entry_id, ext_played_at) " +
                    "VALUES ('https://example.com/a', 'Enclosure', 'fraction', '2026-01-01T00:00:09Z');"
            )
            ConfTable(conn).insert(
                ConfTable.defaultConf().copy(
                    lastSyncAt = "2026-01-01T00:00:09Z",
                    lastPruneAt = "2026-01-01T00:00:09.5Z",
                )
            )

            conn.execSQL("PRAGMA user_version=23;")
        }

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        // The fractional row is the later one; with the old text it came first.
        assertEquals(listOf("fraction", "whole"), db.entry.selectUnread().map { it.id })

        // A preview fetched at :09.500 is after :09.000, so the poll must count
        // it — the unnormalised text compared as smaller than its reference.
        assertEquals(1L, db.entry.countByOgImageFetchedAfter(Instant.parse("2026-01-01T00:00:09Z")))

        assertEquals("2026-01-01T00:00:09.000000000Z", db.conf.select().lastSyncAt)
        assertEquals("2026-01-01T00:00:09.500000000Z", db.conf.select().lastPruneAt)
        assertEquals(
            Instant.parse("2026-01-01T00:00:09Z"),
            db.link.selectByEntryId("fraction").single().extPlayedAt,
        )
        assertEquals(Database.SCHEMA_VERSION, db.readStats().version)
    }

    @Test
    fun freshDatabase_createsTheUnreadIndex() = runBlocking<Unit> {
        val db = Database(BundledSQLiteDriver(), dbFile.absolutePath)
        db.connect()

        assertEquals(1, countIndexes("index_entry_unread_by_feed"))
        assertEquals(1, countIndexes("index_entry_unread_list"))
        assertEquals(1, countIndexes("index_entry_by_feed"))
        assertEquals(1, countIndexes("index_conf_singleton"))
        assertEquals(1, countIndexes("index_entry_unsynced_read"))
        assertEquals(1, countIndexes("index_entry_unsynced_bookmark"))
        assertEquals(1, countIndexes("index_entry_og_image_pending"))
        assertEquals(1, countIndexes("index_entry_og_image_fetched_at"))
        assertEquals(1, countIndexes("index_feed_tag_by_tag"))
        assertEquals(Database.SCHEMA_VERSION, db.readStats().version)
    }

    /**
     * v22 indexes the queries that had none: the read/bookmark push that runs
     * after every toggle, the OG-image queue and its poll, and the tag side of
     * `feed_tag`.
     */
    @Test
    fun migrate_v21ToV22_addsTheQueueAndPushIndexes() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.execSQL(FeedTable.SCHEMA)
            conn.execSQL(EntryTable.SCHEMA)
            conn.execSQL(LinkTable.SCHEMA)
            conn.execSQL(ConfTable.SCHEMA)
            conn.execSQL(TagTable.SCHEMA)
            conn.execSQL(FeedTagTable.SCHEMA)
            conn.execSQL(EntryTable.FEED_INDEX)
            conn.execSQL(EntryTable.UNREAD_INDEX)
            conn.execSQL(EntryTable.UNREAD_LIST_INDEX)
            conn.execSQL(ConfTable.SINGLETON_INDEX)
            conn.execSQL("PRAGMA user_version=21;")
        }

        assertEquals(0, countIndexes("index_entry_unsynced_read"))

        val db = Database(driver, dbFile.absolutePath)
        db.connect()

        assertEquals(1, countIndexes("index_entry_unsynced_read"))
        assertEquals(1, countIndexes("index_entry_unsynced_bookmark"))
        assertEquals(1, countIndexes("index_entry_og_image_pending"))
        assertEquals(1, countIndexes("index_entry_og_image_fetched_at"))
        assertEquals(1, countIndexes("index_feed_tag_by_tag"))
        assertEquals(Database.SCHEMA_VERSION, db.readStats().version)
    }

    /**
     * The migration chain runs in one transaction. A failing step must roll
     * back the schema and `user_version` together, otherwise the next launch
     * retries ALTERs that a previous partial run already applied.
     */
    @Test
    fun failedMigrationRollsBackTheWholeChain() = runBlocking<Unit> {
        val driver = BundledSQLiteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            // The v17 feed shape has no `ext_blocked_words`, so the v16→v17
            // DROP COLUMN fails. The v15→v16 index creation before it must not
            // survive.
            conn.execSQL(FeedTable.SCHEMA)
            conn.execSQL(EntryTable.SCHEMA)
            conn.execSQL(LinkTable.SCHEMA)
            conn.confSchemaBeforeV19()
            conn.execSQL(TagTable.SCHEMA)
            conn.execSQL(FeedTagTable.SCHEMA)
            conn.execSQL(EntryTable.UNREAD_INDEX)
            conn.execSQL("PRAGMA user_version=15;")
        }

        val db = Database(driver, dbFile.absolutePath)
        assertTrue("expected the migration to fail", runCatching { db.connect() }.isFailure)

        assertEquals(15, userVersionOnDisk())
        assertEquals(0, countIndexes("index_entry_unread_list"))
        // The index that already existed before the failed chain is untouched.
        assertEquals(1, countIndexes("index_entry_unread_by_feed"))
    }

    /** The schema version a fresh connection sees, i.e. what survived commit. */
    private fun userVersionOnDisk(): Int =
        BundledSQLiteDriver().open(dbFile.absolutePath).use { conn ->
            conn.prepare("SELECT user_version FROM pragma_user_version;").use { stmt ->
                if (stmt.step()) stmt.getInt(0) else 0
            }
        }

    /** Whether [table] currently has a column named [column]. */
    private fun hasColumn(table: String, column: String): Boolean =
        BundledSQLiteDriver().open(dbFile.absolutePath).use { conn ->
            conn.prepare("SELECT COUNT(*) FROM pragma_table_info(?) WHERE name = ?;").use { stmt ->
                stmt.bindText(1, table)
                stmt.bindText(2, column)
                if (stmt.step()) stmt.getInt(0) > 0 else false
            }
        }

    private fun migrationLink(feedId: String, href: String, rel: AtomLinkRel) = LinkTable.Link(
        id = null,
        feedId = feedId,
        entryId = null,
        href = href,
        rel = rel,
        type = null,
        hreflang = null,
        title = null,
        length = null,
        extEnclosureDownloadProgress = null,
        extCacheUri = null,
    )

    private fun migrationEntry(id: String, feedId: String) = EntryTable.Entry(
        contentType = "html",
        contentSrc = "",
        contentText = "body",
        summary = null,
        id = id,
        feedId = feedId,
        title = "Entry",
        published = Instant.parse("2026-01-01T00:00:00Z"),
        updated = Instant.parse("2026-01-01T00:00:00Z"),
        authorName = "",
        extRead = false,
        extReadSynced = true,
        extBookmarked = false,
        extBookmarkedSynced = true,
        extCommentsUrl = "",
        extOpenGraphImageChecked = true,
        extOpenGraphImageUrl = "",
        extOpenGraphImageFetchedAt = null,
        extOpenGraphImageLog = "[]",
    )

    /** How many indexes of [name] the database has, read through a fresh connection. */
    private fun countIndexes(name: String): Int =
        BundledSQLiteDriver().open(dbFile.absolutePath).use { conn ->
            conn.prepare(
                "SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name=?;",
            ).use { stmt ->
                stmt.bindText(1, name)
                if (stmt.step()) stmt.getInt(0) else 0
            }
        }

    /**
     * Inserts an entry with the v9–v11 column set, which still includes the OG
     * dimension columns. Raw SQL because the current [EntryTable] no longer
     * writes them, so it cannot populate an older schema.
     */
    private fun insertEntryV11(
        conn: SQLiteConnection,
        id: String,
        url: String,
        log: String,
    ) {
        conn.prepare(
            """
            INSERT INTO entry (
                content_type, content_src, content_text, summary, id, feed_id,
                title, published, updated, author_name, ext_read, ext_read_synced,
                ext_bookmarked, ext_bookmarked_synced, ext_comments_url,
                ext_og_image_checked, ext_og_image_url, ext_og_image_width,
                ext_og_image_height, ext_og_image_fetched_at, ext_og_log
            ) VALUES (
                'html', '', '', '', ?, 'feed-1', 'Entry',
                '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z', '',
                0, 1, 0, 1, '',
                1, ?, 0, 0, '', ?
            );
            """.trimIndent()
        ).use { stmt ->
            stmt.bindText(1, id)
            stmt.bindText(2, url)
            stmt.bindText(3, log)
            stmt.step()
        }
    }
}
