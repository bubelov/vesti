package org.vestifeed.db

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.runBlocking

/** Opens a fresh in-memory database and runs the schema migration. */
fun testDb(): Database = Database(BundledSQLiteDriver(), ":memory:").also {
    runBlocking { it.connect() }
}

fun db(): Database = testDb()

/**
 * Schema of the `feed` table up to v16 — the current one plus the
 * `ext_blocked_words` column that the v16→v17 migration drops. Migration tests
 * boot below v17 and therefore need this historical shape, otherwise the drop
 * runs against a table that never had the column.
 */
const val FEED_SCHEMA_V16 = """
    CREATE TABLE feed (
        id TEXT PRIMARY KEY NOT NULL,
        title TEXT NOT NULL,
        ext_open_entries_in_browser INTEGER,
        ext_blocked_words TEXT,
        ext_show_preview_images INTEGER
    ) STRICT;
"""

/**
 * Schema of the `link` table as it looked from v1 through v7 — used by
 * migration tests that boot a DB at an older user_version. Once v8 lands,
 * [org.vestifeed.db.table.LinkTable.SCHEMA] already contains
 * `ext_played` / `ext_played_at`, so any test that wants to exercise the
 * v7→v8 ALTER has to install this older schema explicitly.
 */
const val LINK_SCHEMA_V7 = """
    CREATE TABLE link (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        href TEXT NOT NULL,
        rel TEXT,
        type TEXT,
        hreflang TEXT,
        title TEXT,
        length TEXT,
        feed_id TEXT REFERENCES feed(id),
        entry_id TEXT REFERENCES entry(id),
        ext_enclosure_download_progress REAL,
        ext_cache_uri TEXT,
        UNIQUE(feed_id, href, rel),
        UNIQUE(entry_id, href, rel),
        CHECK ((feed_id IS NULL) <> (entry_id IS NULL))
    ) STRICT;
"""

/**
 * Schema of the `link` table from v8 through v22: the v7 shape plus the
 * `ext_played` columns, still with a nullable `rel`. v23 rebuilds the table to
 * make `rel` `NOT NULL`, so the test for that step installs this explicitly
 * instead of [org.vestifeed.db.table.LinkTable.SCHEMA].
 */
const val LINK_SCHEMA_V8 = """
    CREATE TABLE link (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        href TEXT NOT NULL,
        rel TEXT,
        type TEXT,
        hreflang TEXT,
        title TEXT,
        length TEXT,
        feed_id TEXT REFERENCES feed(id),
        entry_id TEXT REFERENCES entry(id),
        ext_enclosure_download_progress REAL,
        ext_cache_uri TEXT,
        ext_played INTEGER NOT NULL DEFAULT 0,
        ext_played_at TEXT,
        UNIQUE(feed_id, href, rel),
        UNIQUE(entry_id, href, rel),
        CHECK ((feed_id IS NULL) <> (entry_id IS NULL))
    ) STRICT;
"""

/**
 * Schema of the `entry` table as it looked from v1 through v8 — used by
 * migration tests that boot a DB at an older user_version. Once v9 lands,
 * [org.vestifeed.db.table.EntryTable.SCHEMA] already contains
 * `ext_og_log`, so any test that wants to exercise the v8→v9 ALTER has
 * to install this older schema explicitly.
 */
const val ENTRY_SCHEMA_V8 = """
    CREATE TABLE entry (
        content_type TEXT,
        content_src TEXT,
        content_text TEXT,
        summary TEXT,
        id TEXT PRIMARY KEY NOT NULL,
        feed_id TEXT NOT NULL,
        title TEXT NOT NULL,
        published TEXT NOT NULL,
        updated TEXT NOT NULL,
        author_name TEXT NOT NULL,
        ext_read INTEGER NOT NULL,
        ext_read_synced INTEGER NOT NULL,
        ext_bookmarked INTEGER NOT NULL,
        ext_bookmarked_synced INTEGER NOT NULL,
        ext_comments_url TEXT NOT NULL,
        ext_og_image_checked INTEGER NOT NULL,
        ext_og_image_url TEXT NOT NULL,
        ext_og_image_width INTEGER NOT NULL,
        ext_og_image_height INTEGER NOT NULL,
        ext_og_image_fetched_at TEXT NOT NULL DEFAULT ''
    ) STRICT;
"""

/**
 * Schema of the `entry` table as it looked at v9 through v11 — the v8 shape
 * plus `ext_og_log` and the OG image dimension columns. Used by migration
 * tests that boot at v10/v11 and then need the v11→v12 `DROP COLUMN` to have
 * something to remove; [org.vestifeed.db.table.EntryTable.SCHEMA] no longer
 * carries the dimension columns.
 */
const val ENTRY_SCHEMA_V11 = """
    CREATE TABLE entry (
        content_type TEXT,
        content_src TEXT,
        content_text TEXT,
        summary TEXT,
        id TEXT PRIMARY KEY NOT NULL,
        feed_id TEXT NOT NULL,
        title TEXT NOT NULL,
        published TEXT NOT NULL,
        updated TEXT NOT NULL,
        author_name TEXT NOT NULL,
        ext_read INTEGER NOT NULL,
        ext_read_synced INTEGER NOT NULL,
        ext_bookmarked INTEGER NOT NULL,
        ext_bookmarked_synced INTEGER NOT NULL,
        ext_comments_url TEXT NOT NULL,
        ext_og_image_checked INTEGER NOT NULL,
        ext_og_image_url TEXT NOT NULL,
        ext_og_image_width INTEGER NOT NULL,
        ext_og_image_height INTEGER NOT NULL,
        ext_og_image_fetched_at TEXT NOT NULL DEFAULT '',
        ext_og_log TEXT NOT NULL DEFAULT '[]'
    ) STRICT;
"""

/**
 * Schema of the `conf` table as it looked from v9 through v12 — the v12 shape
 * minus the `language` column added by v12→v13. Used by migration tests that
 * boot a DB below v13, so the `ALTER TABLE conf ADD COLUMN language` has not
 * already been applied when [org.vestifeed.db.table.ConfTable.SCHEMA] would
 * have included it.
 */
const val CONF_SCHEMA_V12 = """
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
        show_podcasts_tab INTEGER NOT NULL DEFAULT 0,
        entries_view TEXT NOT NULL DEFAULT 'cards'
    ) STRICT;
"""

/**
 * Schema of the `conf` table at v13 — the v12 shape plus the `language` column.
 * Used by the v13→v14 migration test, which adds the sync timestamps.
 */
const val CONF_SCHEMA_V13 = """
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
        show_podcasts_tab INTEGER NOT NULL DEFAULT 0,
        entries_view TEXT NOT NULL DEFAULT 'cards',
        language TEXT
    ) STRICT;
"""
