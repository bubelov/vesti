package org.vestifeed.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.vestifeed.db.table.ConfTable
import org.vestifeed.db.table.EntryTable
import org.vestifeed.db.table.FeedTable
import org.vestifeed.db.table.FeedTagTable
import org.vestifeed.db.table.LinkTable
import org.vestifeed.db.table.TagTable
import org.vestifeed.dbstats.DbStats
import org.vestifeed.dbstats.DbStatsReader
import org.vestifeed.util.toUrlOrNull

class Database(driver: SQLiteDriver, val path: String) {

    companion object {
        const val NAME = "vesti.db"

        /**
         * The schema version this build creates and migrates to. A database
         * above it was written by a newer build, and opening it would let this
         * one run statements against a schema it does not know.
         */
        const val SCHEMA_VERSION = 21
    }

    private val driver = driver

    private var connection: SQLiteConnection? = null

    private val conn: SQLiteConnection
        get() = connection ?: error("Database.connect() has not been called")

    private var feedTable: FeedTable? = null
    val feed: FeedTable
        get() = feedTable ?: error("Database.connect() has not been called")

    private var entryTable: EntryTable? = null
    val entry: EntryTable
        get() = entryTable ?: error("Database.connect() has not been called")

    private var confTable: ConfTable? = null
    val conf: ConfTable
        get() = confTable ?: error("Database.connect() has not been called")

    private var linkTable: LinkTable? = null
    val link: LinkTable
        get() = linkTable ?: error("Database.connect() has not been called")

    private var tagTable: TagTable? = null
    val tag: TagTable
        get() = tagTable ?: error("Database.connect() has not been called")

    private var feedTagTable: FeedTagTable? = null
    val feedTag: FeedTagTable
        get() = feedTagTable ?: error("Database.connect() has not been called")

    /** Serializes opening the connection so two concurrent callers cannot race. */
    private val connectMutex = Mutex()

    /**
     * Serializes pushes of pending read/bookmark changes. A full sync pushes
     * them from `MinifluxSync`, while an entry action pushes them from its own
     * coroutine (`Sync.pushInBackground`); without this lock the two requests
     * can reach the server out of order and an older state can win. The lock
     * lives on the database so every backend instance built for this database
     * shares it.
     */
    internal val pendingPushMutex = Mutex()

    /**
     * Opens the connection and prepares the schema. It is a separate step from
     * construction because opening and migrating are suspending on the web
     * target.
     */
    suspend fun connect() {
        connectMutex.withLock {
            if (connection != null) return

            val conn = openDatabaseConnection(driver, path)
            try {
                conn.execSQL("PRAGMA foreign_keys = ON;")
                migrate(conn)
            } catch (t: Throwable) {
                // A failed migration must not leave the connection open: the
                // caller gets the error and the next attempt should start from
                // a clean handle (and, on Windows, the file must be closable).
                // Keep a close failure attached without hiding the original one.
                try {
                    conn.close()
                } catch (closeFailure: Throwable) {
                    t.addSuppressed(closeFailure)
                }
                throw t
            }

            feedTable = FeedTable(conn)
            entryTable = EntryTable(conn)
            confTable = ConfTable(conn)
            linkTable = LinkTable(conn)
            tagTable = TagTable(conn)
            feedTagTable = FeedTagTable(conn)
            // Published last: no caller may observe a non-null connection
            // before the table fields are ready. Every caller goes through the
            // mutex, whose release/acquire publishes them safely; a lock-free
            // `connection != null` check could not.
            connection = conn
        }
    }

    /**
     * Runs the whole migration chain in one transaction, so a step that fails
     * rolls back the schema and `user_version` together. Without this, a
     * failure halfway leaves a partially migrated database and the next launch
     * re-runs ALTERs that may already have been applied.
     */
    private suspend fun migrate(conn: SQLiteConnection) {
        withTransaction(conn) {
            migrateLocked(conn)
        }
    }

    private suspend fun migrateLocked(conn: SQLiteConnection) {
        var version = conn.prepare("SELECT user_version FROM pragma_user_version;").use { stmt ->
            if (stmt.step()) stmt.getInt(0) else 0
        }

        // A newer build may have migrated this database to a schema this one
        // does not know. Refusing is safer than running statements against it;
        // the error is what tells the user to update instead of downgrade.
        check(version <= SCHEMA_VERSION) {
            "The database uses schema version $version, newer than this build's " +
                "$SCHEMA_VERSION. Install a newer Vesti to open it."
        }

        if (version == 0) {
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
            // A fresh database is created with the current schema, so it starts
            // at the latest version rather than walking the migration chain.
            conn.execSQL("PRAGMA user_version=$SCHEMA_VERSION;")
            version = SCHEMA_VERSION
        }

        if (version == 1) {
            conn.execSQL("ALTER TABLE conf ADD COLUMN entry_body_font_size INTEGER NOT NULL DEFAULT 16;")
            conn.execSQL("PRAGMA user_version=2;")
            version = 2
        }

        if (version == 2) {
            conn.execSQL("ALTER TABLE conf ADD COLUMN show_author_name INTEGER NOT NULL DEFAULT 0;")
            conn.execSQL("PRAGMA user_version=3;")
            version = 3
        }

        if (version == 3) {
            conn.execSQL("ALTER TABLE conf ADD COLUMN use_built_in_audio_player INTEGER NOT NULL DEFAULT 0;")
            conn.execSQL("PRAGMA user_version=4;")
            version = 4
        }

        if (version == 4) {
            conn.execSQL(TagTable.SCHEMA)
            conn.execSQL(FeedTagTable.SCHEMA)
            conn.execSQL("PRAGMA user_version=5;")
            version = 5
        }

        if (version == 5) {
            conn.execSQL("ALTER TABLE conf ADD COLUMN show_tags_tab INTEGER NOT NULL DEFAULT 0;")
            conn.execSQL("PRAGMA user_version=6;")
            version = 6
        }

        if (version == 6) {
            conn.execSQL("ALTER TABLE conf ADD COLUMN show_podcasts_tab INTEGER NOT NULL DEFAULT 0;")
            conn.execSQL("PRAGMA user_version=7;")
            version = 7
        }

        if (version == 7) {
            conn.execSQL("ALTER TABLE link ADD COLUMN ext_played INTEGER NOT NULL DEFAULT 0;")
            conn.execSQL("ALTER TABLE link ADD COLUMN ext_played_at TEXT;")
            conn.execSQL("PRAGMA user_version=8;")
            version = 8
        }

        if (version == 8) {
            conn.execSQL("ALTER TABLE entry ADD COLUMN ext_og_log TEXT NOT NULL DEFAULT '[]';")
            conn.execSQL("PRAGMA user_version=9;")
            version = 9
        }

        if (version == 9) {
            conn.execSQL("ALTER TABLE conf ADD COLUMN entries_view TEXT NOT NULL DEFAULT 'cards';")
            conn.execSQL("PRAGMA user_version=10;")
            version = 10
        }

        if (version == 10) {
            // Repair entries the OG fetcher saw before sync had inserted their
            // links: it found no alternate link, marked them checked, and never
            // retried, so the stored image URL stayed empty. Reset just those
            // rows (identified by their log, and not already resolved another
            // way) so the fetcher picks them up with the new link-aware query.
            conn.execSQL(
                """
                UPDATE entry SET ext_og_image_checked = 0
                WHERE ext_og_image_checked = 1
                  AND (ext_og_image_url IS NULL OR ext_og_image_url = '')
                  AND ext_og_log LIKE '%No HTML alternate link found%'
                  AND ext_og_log NOT LIKE '%No og:image meta tag found%'
                  AND ext_og_log NOT LIKE '%Could not read OG image dimensions%'
                  AND ext_og_log NOT LIKE '%OG image stored%';
                """.trimIndent()
            )
            conn.execSQL("PRAGMA user_version=11;")
            version = 11
        }

        if (version == 11) {
            // The OG fetcher no longer measures images; the display layer
            // (Coil) downloads and caches them. Drop the now-unused columns.
            conn.execSQL("ALTER TABLE entry DROP COLUMN ext_og_image_width;")
            conn.execSQL("ALTER TABLE entry DROP COLUMN ext_og_image_height;")
            conn.execSQL("PRAGMA user_version=12;")
            version = 12
        }

        if (version == 12) {
            // The UI language override; null means "follow the system locale".
            conn.execSQL("ALTER TABLE conf ADD COLUMN language TEXT;")
            conn.execSQL("PRAGMA user_version=13;")
            version = 13
        }

        if (version == 13) {
            // Wall-clock timestamps for the diagnostics screen and for
            // scheduling the deleted-entry reconcile. The existing
            // minifluxIncrementalSyncTimestamp is a server change cursor, not
            // a sync time, so it cannot serve either purpose.
            conn.execSQL("ALTER TABLE conf ADD COLUMN last_sync_at TEXT;")
            conn.execSQL("ALTER TABLE conf ADD COLUMN last_prune_at TEXT;")
            conn.execSQL("PRAGMA user_version=14;")
            version = 14
        }

        if (version == 14) {
            // The feeds screen and the Unread tab both filter on `ext_read`;
            // without an index they scan every entry row.
            conn.execSQL(EntryTable.UNREAD_INDEX)
            conn.execSQL("PRAGMA user_version=15;")
            version = 15
        }

        if (version == 15) {
            // The entry lists filter on the two flags and sort by `published`;
            // this index supplies the rows in order, so no temporary B-tree is
            // built for the ORDER BY.
            conn.execSQL(EntryTable.UNREAD_LIST_INDEX)
            conn.execSQL("PRAGMA user_version=16;")
            version = 16
        }

        if (version == 16) {
            // Blocked words were an experiment that never filtered anything;
            // the setting is gone, so drop its column.
            conn.execSQL("ALTER TABLE feed DROP COLUMN ext_blocked_words;")
            conn.execSQL("PRAGMA user_version=17;")
            version = 17
        }

        if (version == 17) {
            // Embedded RSS feeds used the site's <link> as their identity.
            // Sites that publish several feeds under one link collided there,
            // so re-key existing rows to the feed document URL (their self
            // link). Miniflux feeds have numeric ids and are left alone.
            rekeyEmbeddedFeedsBySelfLink(conn)
            conn.execSQL("PRAGMA user_version=18;")
            version = 18
        }

        if (version == 18) {
            // The reader's own DeepSeek API key, entered in settings. Null
            // until then, which is what keeps the experimental AI actions
            // hidden.
            conn.execSQL("ALTER TABLE conf ADD COLUMN deepseek_api_key TEXT;")
            conn.execSQL("PRAGMA user_version=19;")
            version = 19
        }

        if (version == 19) {
            // Every per-feed query (the feed screen, the embedded-sync identity
            // map, feed deletion) filters on `feed_id`, which no index led with;
            // each one scanned the whole entry table.
            conn.execSQL(EntryTable.FEED_INDEX)
            conn.execSQL("PRAGMA user_version=20;")
            version = 20
        }

        if (version == 20) {
            // `conf` is a singleton, but nothing in the schema said so: a caller
            // that inserted without deleting first appended a second row, and
            // `select` then read whichever one came first. Collapse any extras
            // (the oldest wins, matching what readers saw) before adding the
            // column the unique index needs.
            conn.execSQL("DELETE FROM conf WHERE rowid NOT IN (SELECT MIN(rowid) FROM conf);")
            if (!confHasSingletonColumn(conn)) {
                conn.execSQL("ALTER TABLE conf ADD COLUMN id INTEGER NOT NULL DEFAULT 1;")
            }
            conn.execSQL(ConfTable.SINGLETON_INDEX)
            conn.execSQL("PRAGMA user_version=21;")
            version = 21
        }
    }

    /**
     * Whether `conf` already carries the singleton `id` column.
     *
     * The v20→v21 step is the only one whose input shape varies: databases
     * migrated from v19 do not have the column, while test fixtures built from
     * the current [ConfTable.SCHEMA] do, and `ALTER TABLE ... ADD COLUMN` fails
     * on a duplicate.
     */
    private suspend fun confHasSingletonColumn(conn: SQLiteConnection): Boolean =
        conn.prepare("SELECT COUNT(*) FROM pragma_table_info('conf') WHERE name = 'id';").use { stmt ->
            stmt.step() && stmt.getInt(0) > 0
        }

    /**
     * Moves every non-numeric (embedded) feed that has a distinct, valid self
     * link to that link as its id.
     *
     * Child rows are re-pointed to a copy of the feed before the old row is
     * deleted, which keeps the foreign keys satisfied at every step. A feed
     * whose target id is already taken is skipped rather than merged, so an
     * unusual collision cannot destroy either subscription.
     */
    private suspend fun rekeyEmbeddedFeedsBySelfLink(conn: SQLiteConnection) {
        val remaps = mutableListOf<Pair<String, String>>()
        val seen = mutableSetOf<String>()
        conn.prepare(
            """
            SELECT f.id, l.href
            FROM feed f
            JOIN link l ON l.feed_id = f.id
            WHERE l.rel = 'Self' AND l.entry_id IS NULL
            ORDER BY l.id;
            """
        ).use { stmt ->
            while (stmt.step()) {
                val oldId = stmt.getText(0)
                val newId = stmt.getText(1)
                if (oldId.toLongOrNull() != null) continue // Miniflux keeps its numeric id.
                if (oldId == newId || !seen.add(oldId)) continue
                if (newId.toUrlOrNull() == null) continue
                remaps += oldId to newId
            }
        }

        for ((oldId, newId) in remaps) {
            if (feedExists(conn, newId)) continue

            conn.prepare(
                "INSERT INTO feed (id, title, ext_open_entries_in_browser, ext_show_preview_images) " +
                    "SELECT ?, title, ext_open_entries_in_browser, ext_show_preview_images " +
                    "FROM feed WHERE id = ?;",
            ).use { stmt ->
                stmt.bindText(1, newId)
                stmt.bindText(2, oldId)
                stmt.step()
            }

            // The table names are fixed literals, never user input.
            listOf("entry", "link", "feed_tag").forEach { table ->
                conn.prepare("UPDATE $table SET feed_id = ? WHERE feed_id = ?;").use { stmt ->
                    stmt.bindText(1, newId)
                    stmt.bindText(2, oldId)
                    stmt.step()
                }
            }

            conn.prepare("DELETE FROM feed WHERE id = ?;").use { stmt ->
                stmt.bindText(1, oldId)
                stmt.step()
            }
        }
    }

    private suspend fun feedExists(conn: SQLiteConnection, id: String): Boolean =
        conn.prepare("SELECT 1 FROM feed WHERE id = ?;").use { stmt ->
            stmt.bindText(1, id)
            stmt.step()
        }

    /**
     * Runs [block] in a database transaction, rolling back if it throws.
     *
     * The connection's serialization lock is held for the whole block (see
     * [LockingSQLiteConnection.transaction] on JVM/Android), so no other
     * statement can interleave with the transaction.
     */
    suspend fun transaction(block: suspend () -> Unit) {
        withTransaction(conn, block)
    }

    /**
     * Closes the underlying connection and forgets the tables, so a later
     * [connect] opens a fresh handle. Calling it twice is a no-op.
     */
    fun close() {
        val open = connection ?: return
        // The fields are cleared before the handle is closed: a caller that
        // races with this one gets "connect() has not been called" instead of
        // touching a connection that is being torn down. Statements already
        // prepared are drained by the connection's own lock, which close()
        // takes last.
        connection = null
        feedTable = null
        entryTable = null
        confTable = null
        linkTable = null
        tagTable = null
        feedTagTable = null
        open.close()
    }

    /**
     * Reads the database stats shown by the settings screen. It is a plain
     * read, but every statement goes through the connection lock, so calling
     * it from a background dispatcher cannot interleave with a running sync.
     */
    suspend fun readStats(): DbStats = DbStatsReader(conn).read()

    /**
     * Deletes local entries that no longer exist on the server, along with
     * their links. Only numeric entry IDs are considered: Miniflux uses numeric
     * IDs, while embedded entries use URLs and must never be pruned by a
     * Miniflux reconcile.
     *
     * The server ID set is the union of two scans in the caller, so a page
     * shift during a scan can only make the prune more conservative (an entry
     * that disappeared from one page but is still live appears in the other).
     * Returns the number of deleted entries.
     */
    suspend fun pruneEntriesNotIn(serverIds: Set<Long>): Int {
        // An empty set means the scan failed or the account has no entries;
        // never interpret that as "delete everything".
        if (serverIds.isEmpty()) return 0

        return withTransaction(conn) {
            val stale = mutableListOf<String>()
            conn.prepare("SELECT id FROM entry;").use { stmt ->
                while (stmt.step()) {
                    val id = stmt.getText(0)
                    val numericId = id.toLongOrNull() ?: continue
                    if (numericId !in serverIds) stale.add(id)
                }
            }

            if (stale.isEmpty()) return@withTransaction 0

            stale.chunked(SQL_VARIABLE_CHUNK_SIZE).forEach { chunk ->
                val placeholders = chunk.joinToString(",") { "?" }

                // Links reference entries, so they must go first.
                conn.prepare("DELETE FROM link WHERE entry_id IN ($placeholders);").use { stmt ->
                    chunk.forEachIndexed { index, id -> stmt.bindText(index + 1, id) }
                    stmt.step()
                }
                conn.prepare("DELETE FROM entry WHERE id IN ($placeholders);").use { stmt ->
                    chunk.forEachIndexed { index, id -> stmt.bindText(index + 1, id) }
                    stmt.step()
                }
            }

            stale.size
        }
    }
}
