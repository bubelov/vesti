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
import org.vestifeed.platform.PlatformLock
import org.vestifeed.util.toDbString
import org.vestifeed.util.toInstantOrNull
import org.vestifeed.util.toUrlOrNull

class Database(private val driver: SQLiteDriver, val path: String) {

    companion object {
        const val NAME = "vesti.db"

        /**
         * The schema version this build creates and migrates to. A database
         * above it was written by a newer build, and opening it would let this
         * one run statements against a schema it does not know.
         */
        const val SCHEMA_VERSION = 24
    }

    /**
     * Everything a live database exposes: the handle and the tables built on
     * it, as one immutable value.
     *
     * They are published and withdrawn together, under [stateLock], so no
     * caller can observe a half-opened database — a table whose connection is
     * not visible yet, or a connection whose tables are missing. One immutable
     * value also means a reader that has already been handed the handle keeps
     * a consistent view while [close] withdraws it.
     */
    private class Open(
        val connection: SQLiteConnection,
        val feed: FeedTable,
        val entry: EntryTable,
        val conf: ConfTable,
        val link: LinkTable,
        val tag: TagTable,
        val feedTag: FeedTagTable,
    )

    /**
     * Guards [open] and [closeGeneration]. It is only ever held for a handful
     * of instructions and never across a suspension, so a `suspend` caller can
     * safely enter it.
     */
    private val stateLock = PlatformLock()

    private var open: Open? = null

    /**
     * Bumped by [close]. [connect] captures it before the slow part and
     * refuses to publish if it moved: a close that arrives while the
     * connection is being opened or migrated wins, instead of leaving a handle
     * that the caller believes closed and nobody owns.
     */
    private var closeGeneration = 0L

    private inline fun <T> withState(block: () -> T): T {
        stateLock.lock()
        try {
            return block()
        } finally {
            stateLock.unlock()
        }
    }

    private val live: Open
        get() = withState { open } ?: error("Database.connect() has not been called")

    private val conn: SQLiteConnection
        get() = live.connection

    val feed: FeedTable
        get() = live.feed

    val entry: EntryTable
        get() = live.entry

    val conf: ConfTable
        get() = live.conf

    val link: LinkTable
        get() = live.link

    val tag: TagTable
        get() = live.tag

    val feedTag: FeedTagTable
        get() = live.feedTag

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
            // Read under one lock acquisition: the generation matters only if
            // nothing is published, and a close() cannot slip between the two
            // reads in a way that matters (it bumps the generation either way).
            val (alreadyOpen, generation) = withState { (open != null) to closeGeneration }
            if (alreadyOpen) return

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

            val opened = Open(
                connection = conn,
                feed = FeedTable(conn),
                entry = EntryTable(conn),
                conf = ConfTable(conn),
                link = LinkTable(conn),
                tag = TagTable(conn),
                feedTag = FeedTagTable(conn),
            )
            // Published last, and only if no close() arrived while the schema
            // was being prepared. The lock's release/acquire hands the whole
            // value to every reader.
            val published = withState {
                if (closeGeneration != generation) {
                    false
                } else {
                    open = opened
                    true
                }
            }
            if (!published) opened.connection.close()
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
            conn.execSQL(EntryTable.UNSYNCED_READ_INDEX)
            conn.execSQL(EntryTable.UNSYNCED_BOOKMARK_INDEX)
            conn.execSQL(EntryTable.OG_IMAGE_PENDING_INDEX)
            conn.execSQL(EntryTable.OG_IMAGE_FETCHED_AT_INDEX)
            conn.execSQL(ConfTable.SINGLETON_INDEX)
            conn.execSQL(FeedTagTable.TAG_INDEX)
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

        if (version == 21) {
            // The push path (see EntryTable.UNSYNCED_READ_INDEX) is the only
            // query that runs after every single read/bookmark toggle, and it
            // used to scan and sort the whole entry table. Both partial
            // indexes hold just the pending rows.
            conn.execSQL(EntryTable.UNSYNCED_READ_INDEX)
            conn.execSQL(EntryTable.UNSYNCED_BOOKMARK_INDEX)
            // The OG fetcher's queue and the entries view's poll for freshly
            // downloaded previews had no index either.
            conn.execSQL(EntryTable.OG_IMAGE_PENDING_INDEX)
            conn.execSQL(EntryTable.OG_IMAGE_FETCHED_AT_INDEX)
            // `feed_tag` could only be searched by `feed_id` (the leading
            // column of its primary key), so a tag's feeds — and the cascade
            // when a tag is deleted — scanned it.
            conn.execSQL(FeedTagTable.TAG_INDEX)
            conn.execSQL("PRAGMA user_version=22;")
            version = 22
        }

        if (version == 22) {
            makeLinkRelNotNull(conn)
            conn.execSQL("PRAGMA user_version=23;")
            version = 23
        }

        if (version == 23) {
            // Instants used to be stored as `Instant.toString()`, which omits
            // the fraction when the nanosecond part is zero and otherwise
            // emits 3, 6 or 9 digits. The lists and the OG-image poll compare
            // those columns as text, so their order was only right while every
            // value in a second had the same width. Rewrite the existing rows
            // to the fixed-width form; the schema itself does not change.
            normaliseInstantText(conn)
            conn.execSQL("PRAGMA user_version=24;")
            version = 24
        }
    }

    /**
     * Rewrites every stored instant to the fixed-width form
     * [org.vestifeed.util.toDbString] writes, repairing the rows that v23 and
     * earlier wrote with a varying fraction width.
     *
     * Nothing about the tables changes, so no rebuild is needed. Rows are
     * collected before they are updated because SQLite leaves the behaviour
     * undefined when a cursor's own table is written while it is being
     * scanned; NULL and unparseable text stay as they are.
     */
    private suspend fun normaliseInstantText(conn: SQLiteConnection) {
        val entries = conn.prepare(
            "SELECT id, published, updated, ext_og_image_fetched_at FROM entry;"
        ).use { stmt ->
            buildList {
                while (stmt.step()) {
                    add(
                        StoredEntryInstants(
                            id = stmt.getText(0),
                            published = stmt.getText(1),
                            updated = stmt.getText(2),
                            fetchedAt = stmt.getText(3),
                        )
                    )
                }
            }
        }
        if (entries.isNotEmpty()) {
            conn.prepare(
                "UPDATE entry SET published = ?, updated = ?, ext_og_image_fetched_at = ? WHERE id = ?;"
            ).use { stmt ->
                entries.forEach { row ->
                    stmt.bindText(1, row.published.normalisedInstantText())
                    stmt.bindText(2, row.updated.normalisedInstantText())
                    stmt.bindText(3, row.fetchedAt.normalisedInstantText())
                    stmt.bindText(4, row.id)
                    stmt.step()
                    stmt.reset()
                }
            }
        }

        val links = conn.prepare(
            "SELECT id, ext_played_at FROM link WHERE ext_played_at IS NOT NULL;"
        ).use { stmt ->
            buildList {
                while (stmt.step()) add(stmt.getLong(0) to stmt.getText(1))
            }
        }
        if (links.isNotEmpty()) {
            conn.prepare("UPDATE link SET ext_played_at = ? WHERE id = ?;").use { stmt ->
                links.forEach { (id, playedAt) ->
                    stmt.bindText(1, playedAt.normalisedInstantText())
                    stmt.bindLong(2, id)
                    stmt.step()
                    stmt.reset()
                }
            }
        }

        // The conf row is a singleton and may not exist yet on a fresh install.
        val conf = conn.prepare("SELECT last_sync_at, last_prune_at FROM conf;").use { stmt ->
            if (stmt.step()) stmt.getTextOrNull(0) to stmt.getTextOrNull(1) else null
        }
        if (conf != null) {
            conn.prepare("UPDATE conf SET last_sync_at = ?, last_prune_at = ?;").use { stmt ->
                stmt.bindTextOrNull(1, conf.first?.normalisedInstantText())
                stmt.bindTextOrNull(2, conf.second?.normalisedInstantText())
                stmt.step()
            }
        }
    }

    /** Reformats one stored instant; text that does not parse is left alone. */
    private fun String.normalisedInstantText(): String =
        toInstantOrNull()?.toDbString() ?: this

    private class StoredEntryInstants(
        val id: String,
        val published: String,
        val updated: String,
        val fetchedAt: String,
    )

    /**
     * Rebuilds `link` so that `rel` cannot be NULL, which is what makes
     * `UNIQUE(feed_id, href, rel)` and `UNIQUE(entry_id, href, rel)` work:
     * SQLite treats NULLs as distinct, so a row without a rel never conflicted
     * with anything and the same link could be stored twice.
     *
     * The rebuild is the only way to change a column's nullability — SQLite
     * cannot `ALTER` it — and it doubles as the repair. Historical rows are
     * normalised to the empty rel ("specified, but unknown"; it matches none of
     * the `rel = '...'` predicates, so nothing starts treating them as article
     * URLs), and the copy keeps only:
     *
     *  - the oldest row per `(owner, href, rel)`, collapsing the duplicates the
     *    ineffective constraint allowed — after normalisation, so a NULL row
     *    cannot collide with an existing empty one;
     *  - rows whose feed or entry still exists, because a link pointing at a
     *    deleted owner would fail the foreign key on the way in and abort the
     *    whole migration.
     */
    private suspend fun makeLinkRelNotNull(conn: SQLiteConnection) {
        // The v23 shape, frozen here on purpose: a later change to
        // [LinkTable.SCHEMA] must not change what this step produces.
        conn.execSQL(
            """
            CREATE TABLE link_rebuild (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                href TEXT NOT NULL,
                rel TEXT NOT NULL,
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
            """.trimIndent()
        )
        conn.execSQL(
            """
            INSERT INTO link_rebuild (
                id, href, rel, type, hreflang, title, length, feed_id, entry_id,
                ext_enclosure_download_progress, ext_cache_uri, ext_played, ext_played_at
            )
            SELECT
                l.id, l.href, IFNULL(l.rel, ''), l.type, l.hreflang, l.title, l.length,
                l.feed_id, l.entry_id, l.ext_enclosure_download_progress, l.ext_cache_uri,
                l.ext_played, l.ext_played_at
            FROM link l
            JOIN (
                SELECT MIN(id) AS id
                FROM link
                GROUP BY feed_id, entry_id, href, IFNULL(rel, '')
            ) keep ON keep.id = l.id
            WHERE (l.feed_id IS NULL OR EXISTS (SELECT 1 FROM feed f WHERE f.id = l.feed_id))
              AND (l.entry_id IS NULL OR EXISTS (SELECT 1 FROM entry e WHERE e.id = l.entry_id));
            """.trimIndent()
        )
        conn.execSQL("DROP TABLE link;")
        conn.execSQL("ALTER TABLE link_rebuild RENAME TO link;")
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
                if (oldId == newId) continue
                // Reject an unusable self link before claiming the feed: a
                // relative or malformed first `Self` row must not stop a
                // later, valid one from being used. The scan is ordered by
                // link id, so the lowest-id valid self link still wins.
                if (newId.toUrlOrNull() == null) continue
                if (!seen.add(oldId)) continue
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
     * statement can interleave with the transaction. For the same reason
     * **the block must not suspend** — no `delay`, no network call, no
     * `yield`: the lock is owned by the thread that took it, and a resume on
     * another thread would block forever. Every table method this block may
     * call is synchronous on those targets.
     */
    suspend fun transaction(block: suspend () -> Unit) {
        withTransaction(conn, block)
    }

    /**
     * Closes the underlying connection and withdraws the tables, so a later
     * [connect] opens a fresh handle. Calling it twice is a no-op.
     *
     * A close that arrives while [connect] is still opening or migrating the
     * database cancels that publish: the freshly opened handle is closed and
     * nothing is left open.
     */
    fun close() {
        // Withdrawing the value is what makes a racing caller get
        // "connect() has not been called" instead of touching a connection
        // that is being torn down. Taking it out under the lock also stops a
        // connect() that is still in flight from publishing afterwards: it
        // compares [closeGeneration] before it does.
        val closing = withState {
            closeGeneration++
            val current = open
            open = null
            current
        } ?: return
        // Closed outside the state lock: the handle's own lock drains the
        // statements already prepared on it, which can take as long as the
        // caller's query, and a statement being drained re-enters the state
        // lock to fetch its tables.
        closing.connection.close()
    }

    /**
     * Reads the database stats shown by the settings screen. It is a plain
     * read, but every statement goes through the connection lock, so calling
     * it from a background dispatcher cannot interleave with a running sync.
     */
    suspend fun readStats(): DbStats = DbStatsReader(conn).read()

    /**
     * Exports a complete SQL backup of the database. The dump runs inside one
     * transaction so concurrently running syncs or UI writes cannot interleave
     * between the tables and leave a half-updated snapshot. The script carries
     * every value verbatim, including stored credentials; treat the result as
     * sensitive.
     */
    suspend fun exportBackup(): String = withTransaction(conn) { dumpDatabaseSql(conn) }

    /**
     * Replaces the whole database with the backup script [sql], then migrates
     * it to the current schema if the backup came from an older build. The
     * replacement and migration run in one transaction, so a malformed or
     * incompatible backup leaves the existing database untouched. A backup
     * from a newer schema is refused rather than downgraded.
     */
    suspend fun restoreBackup(sql: String) {
        val backup = parseBackupSql(sql)
        check(backup.schemaVersion <= SCHEMA_VERSION) {
            "The backup uses schema version ${backup.schemaVersion}, newer than this build's " +
                "$SCHEMA_VERSION. Install a newer Vesti to restore it."
        }

        conn.execSQL("PRAGMA foreign_keys = OFF;")
        try {
            withTransaction(conn) {
                dropAllObjects(conn)
                for (statement in backup.statements) {
                    conn.execSQL(statement)
                }
                conn.execSQL("PRAGMA user_version=${backup.schemaVersion};")
                migrateLocked(conn)
            }
        } finally {
            conn.execSQL("PRAGMA foreign_keys = ON;")
        }
    }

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
