package org.vestifeed.db.table

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import kotlin.time.Clock
import kotlin.time.Instant
import org.vestifeed.db.SQL_VARIABLE_CHUNK_SIZE
import org.vestifeed.db.bindTextOrNull
import org.vestifeed.db.getBoolOrNull
import org.vestifeed.db.getTextOrNull
import org.vestifeed.util.toDbString
import org.vestifeed.util.toInstant
import org.vestifeed.util.toInstantOrNull
import kotlin.use

class EntryTable(private val conn: SQLiteConnection) {
    companion object {
        const val SCHEMA = """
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
                ext_og_image_fetched_at TEXT NOT NULL DEFAULT '',
                ext_og_log TEXT NOT NULL DEFAULT '[]'
            ) STRICT;
        """

        /**
         * Index for the unread queries, which are the hot path of the UI: the
         * Unread tab (`ext_read = 0 AND ext_bookmarked = 0`), the unread badge
         * and the per-feed unread counts (`ext_read = 0 GROUP BY feed_id`).
         *
         * Without it every one of those scans the whole entry table. With
         * `(ext_read, feed_id)` SQLite seeks to the unread rows and reads them
         * in feed order, so the grouped count needs no temporary b-tree either.
         */
        const val UNREAD_INDEX = """
            CREATE INDEX index_entry_unread_by_feed ON entry(ext_read, feed_id);
        """

        /**
         * Index for the per-feed queries: the feed screen's two lists, the
         * embedded-sync article-URL map, and the delete path all filter on
         * `feed_id`, and the lists sort by `published`. Without it SQLite scans
         * every entry row and sorts the matches in a temporary B-tree; with it
         * the rows arrive in publish order for one feed.
         */
        const val FEED_INDEX = """
            CREATE INDEX index_entry_by_feed ON entry(feed_id, published);
        """

        /**
         * Index for the two entry lists, which sort every row they filter:
         *
         *   WHERE ext_bookmarked = 0 AND ext_read = 0 ORDER BY published DESC
         *   WHERE ext_bookmarked = 1                  ORDER BY published DESC
         *
         * Both flags are equality predicates and `published` is the sort key, so
         * the unread query reads the index in order and needs no temporary
         * B-tree. `ext_bookmarked` leads because the Saved list constrains only
         * that column.
         *
         * The Saved query still sorts: with only `ext_bookmarked` constrained,
         * `ext_read` splits the index into two ordered runs, so SQLite builds a
         * temporary B-tree. A second index on `(ext_bookmarked, published)` would
         * remove it, at the cost of another index to maintain on every sync.
         *
         * Instants are stored as ISO-8601 UTC text with a fixed nine-digit
         * fraction ([org.vestifeed.util.toDbString]), so their lexicographic
         * order is their chronological order. The width has to be constant:
         * `Instant.toString` drops the fraction when it is zero, and then
         * `…:09.123Z` sorts before the earlier `…:09Z`.
         *
         * Every list query breaks `published` ties on `rowid DESC`, the most
         * recently inserted row first — a bulk-imported feed has hundreds of
         * entries sharing one second, and without a tiebreaker their order is
         * whatever the scan happens to produce. The rowid is an index's
         * implicit last key, so the tiebreaker costs no sort: SQLite scans the
         * index backwards and gets `published DESC, rowid DESC` for free.
         */
        const val UNREAD_LIST_INDEX = """
            CREATE INDEX index_entry_unread_list ON entry(ext_bookmarked, ext_read, published);
        """

        /**
         * Index for the push path ([selectUnsyncedReadStates]), which sends the
         * local read changes the server has not seen yet. It is the hot query
         * of that path: `Sync.pushInBackground` runs it after every read
         * toggle, and without an index each one scanned — and sorted — the
         * whole entry table to find a handful of pending rows.
         *
         * The index is partial on the pending state, so it holds one entry per
         * pending row instead of one per entry and is empty whenever nothing
         * is pending. SQLite only uses a partial index when it can prove the
         * query's WHERE clause implies the index's, which is why the query
         * spells the predicate with a literal `0` instead of a bound `?`.
         * `id` and `ext_read` are both in the index so the scan never touches
         * the table.
         */
        const val UNSYNCED_READ_INDEX = """
            CREATE INDEX index_entry_unsynced_read ON entry(id, ext_read) WHERE ext_read_synced = 0;
        """

        /** The bookmark half of [UNSYNCED_READ_INDEX], for [selectUnsyncedBookmarkStates]. */
        const val UNSYNCED_BOOKMARK_INDEX = """
            CREATE INDEX index_entry_unsynced_bookmark ON entry(id, ext_bookmarked) WHERE ext_bookmarked_synced = 0;
        """

        /**
         * Index for the OG-image queue ([selectPendingOgImageEntries]), which
         * asks for the newest unchecked entries in publish order.
         *
         * The partial predicate (again spelled with a literal `0` so SQLite
         * can match it) keeps one index entry per *unchecked* row, and its
         * `published` key supplies the rows already ordered: the `LIMIT`
         * stops the scan after one batch instead of sorting the table on every
         * polling iteration.
         */
        const val OG_IMAGE_PENDING_INDEX = """
            CREATE INDEX index_entry_og_image_pending ON entry(published) WHERE ext_og_image_checked = 0;
        """

        /**
         * Index for [countByOgImageFetchedAfter], the entries view's poll for
         * freshly downloaded previews: a range on `ext_og_image_fetched_at`,
         * which is the whole predicate.
         */
        const val OG_IMAGE_FETCHED_AT_INDEX = """
            CREATE INDEX index_entry_og_image_fetched_at ON entry(ext_og_image_fetched_at);
        """

        /**
         * The projection every entries-list query returns, in exactly the order
         * [statementToEntriesAdapterRow] reads it. The list queries (all,
         * unread, bookmarked, one feed, one tag) share it so their rows cannot
         * drift apart — and so only one place has to stay in step with
         * [EntriesAdapterRow].
         */
        private const val LIST_COLUMNS = """
            e.id, e.feed_id, e.ext_bookmarked, e.ext_og_image_url,
            e.title,
            f.title as feed_title, f.ext_show_preview_images,
            e.published, e.summary, e.ext_read, f.ext_open_entries_in_browser,
            e.author_name
        """

        /** The `FROM` clause matching [LIST_COLUMNS]. */
        private const val LIST_FROM = """
            FROM entry e
            JOIN feed f ON f.id = e.feed_id
        """
    }

    data class Entry(
        val contentType: String?,
        val contentSrc: String?,
        val contentText: String?,
        val summary: String?,
        val id: String,
        val feedId: String,
        val title: String,
        val published: Instant,
        val updated: Instant,
        val authorName: String,
        val extRead: Boolean,
        val extReadSynced: Boolean,
        val extBookmarked: Boolean,
        val extBookmarkedSynced: Boolean,
        val extCommentsUrl: String,
        val extOpenGraphImageChecked: Boolean,
        val extOpenGraphImageUrl: String,
        val extOpenGraphImageFetchedAt: Instant?,
        val extOpenGraphImageLog: String,
    )

    private fun SQLiteStatement.toEntry(): Entry {
        return Entry(
            contentType = this.getTextOrNull(0),
            contentSrc = this.getTextOrNull(1),
            contentText = this.getTextOrNull(2),
            summary = this.getTextOrNull(3),
            id = this.getText(4),
            feedId = this.getText(5),
            title = this.getText(6),
            published = this.getText(7).toInstant(),
            updated = this.getText(8).toInstant(),
            authorName = this.getText(9),
            extRead = this.getInt(10) == 1,
            extReadSynced = this.getInt(11) == 1,
            extBookmarked = this.getInt(12) == 1,
            extBookmarkedSynced = this.getInt(13) == 1,
            extCommentsUrl = this.getText(14),
            extOpenGraphImageChecked = this.getInt(15) == 1,
            extOpenGraphImageUrl = this.getText(16),
            extOpenGraphImageFetchedAt = this.getTextOrNull(17)?.toInstantOrNull(),
            extOpenGraphImageLog = this.getText(18),
        )
    }

    suspend fun insertOrReplace(entries: List<Entry>) {
        conn.prepare(
            """
            INSERT INTO
            entry (content_type, content_src, content_text, summary, id, feed_id, title, published, updated, author_name, ext_read, ext_read_synced, ext_bookmarked, ext_bookmarked_synced, ext_comments_url, ext_og_image_checked, ext_og_image_url, ext_og_image_fetched_at, ext_og_log)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET
                content_type = excluded.content_type,
                content_src = excluded.content_src,
                content_text = excluded.content_text,
                summary = excluded.summary,
                feed_id = excluded.feed_id,
                title = excluded.title,
                published = excluded.published,
                updated = excluded.updated,
                author_name = excluded.author_name,
                ext_comments_url = excluded.ext_comments_url,
                ext_read = CASE WHEN ext_read_synced = 1 THEN excluded.ext_read ELSE ext_read END,
                ext_read_synced = CASE WHEN ext_read_synced = 1 THEN excluded.ext_read_synced ELSE ext_read_synced END,
                ext_bookmarked = CASE WHEN ext_bookmarked_synced = 1 THEN excluded.ext_bookmarked ELSE ext_bookmarked END,
                ext_bookmarked_synced = CASE WHEN ext_bookmarked_synced = 1 THEN excluded.ext_bookmarked_synced ELSE ext_bookmarked_synced END;
            """
        ).use { stmt ->
            entries.forEach { entry ->
                stmt.bindTextOrNull(1, entry.contentType)
                stmt.bindTextOrNull(2, entry.contentSrc)
                stmt.bindTextOrNull(3, entry.contentText)
                stmt.bindTextOrNull(4, entry.summary)
                stmt.bindText(5, entry.id)
                stmt.bindText(6, entry.feedId)
                stmt.bindText(7, entry.title)
                stmt.bindText(8, entry.published.toDbString())
                stmt.bindText(9, entry.updated.toDbString())
                stmt.bindText(10, entry.authorName)
                stmt.bindInt(11, if (entry.extRead) 1 else 0)
                stmt.bindInt(12, if (entry.extReadSynced) 1 else 0)
                stmt.bindInt(13, if (entry.extBookmarked) 1 else 0)
                stmt.bindInt(14, if (entry.extBookmarkedSynced) 1 else 0)
                stmt.bindText(15, entry.extCommentsUrl)
                stmt.bindInt(16, if (entry.extOpenGraphImageChecked) 1 else 0)
                stmt.bindText(17, entry.extOpenGraphImageUrl)
                stmt.bindText(18, entry.extOpenGraphImageFetchedAt?.toDbString() ?: "")
                stmt.bindText(19, entry.extOpenGraphImageLog)
                stmt.step()
                stmt.reset()
            }
        }
    }

    suspend fun selectById(entryId: String): Entry? {
        conn.prepare(
            """
            SELECT content_type, content_src, content_text, summary, id, feed_id, title, published, updated, author_name, ext_read, ext_read_synced, ext_bookmarked, ext_bookmarked_synced, ext_comments_url, ext_og_image_checked, ext_og_image_url, ext_og_image_fetched_at, ext_og_log
            FROM entry
            WHERE id = ?;
            """
        ).use { stmt ->
            stmt.bindText(1, entryId)
            return if (stmt.step()) stmt.toEntry() else null
        }
    }

    /** Local read/bookmark state and whether it has been delivered remotely. */
    data class LocalState(
        val extRead: Boolean,
        val extReadSynced: Boolean,
        val extBookmarked: Boolean,
        val extBookmarkedSynced: Boolean,
    )

    /** The local state of every entry in [feedId], keyed by entry id. */
    suspend fun selectLocalStatesByFeedId(feedId: String): Map<String, LocalState> {
        conn.prepare(
            """
            SELECT id, ext_read, ext_read_synced, ext_bookmarked, ext_bookmarked_synced
            FROM entry
            WHERE feed_id = ?;
            """
        ).use { stmt ->
            stmt.bindText(1, feedId)
            return buildMap {
                while (stmt.step()) {
                    put(
                        stmt.getText(0),
                        LocalState(
                            extRead = stmt.getInt(1) == 1,
                            extReadSynced = stmt.getInt(2) == 1,
                            extBookmarked = stmt.getInt(3) == 1,
                            extBookmarkedSynced = stmt.getInt(4) == 1,
                        ),
                    )
                }
            }
        }
    }

    data class EntriesAdapterRow(
        override val id: String,
        val feedId: String,
        override val extBookmarked: Boolean,
        override val extShowPreviewImages: Boolean?,
        override val extOpenGraphImageUrl: String,
        override val title: String,
        override val feedTitle: String,
        override val published: Instant,
        override val authorName: String,
        override val summary: String,
        override val extRead: Boolean,
        override val extOpenEntriesInBrowser: Boolean,
    ) : org.vestifeed.entries.EntryRowMappable

    suspend fun selectByFeedId(feedId: String): List<EntriesAdapterRow> {
        conn.prepare(
            """
            SELECT $LIST_COLUMNS
            $LIST_FROM
            WHERE e.feed_id = ?
            ORDER BY e.published DESC, e.rowid DESC;
            """
        ).use { stmt ->
            stmt.bindText(1, feedId)
            return buildList {
                while (stmt.step()) {
                    add(statementToEntriesAdapterRow(stmt))
                }
            }
        }
    }

    /**
     * The unread entries of one feed. [selectByFeedId] returns every entry; the
     * feed screen only ever shows what is still to be read, so the predicate is
     * applied here instead of loading the read rows and dropping them in
     * memory.
     *
     * Unlike the Unread tab ([selectUnread]), a bookmarked entry stays in its
     * feed's list: bookmarking is how a reader keeps an article for later, not
     * a way to hide it from the feed it came from.
     */
    suspend fun selectUnreadByFeedId(feedId: String): List<EntriesAdapterRow> {
        conn.prepare(
            """
            SELECT $LIST_COLUMNS
            $LIST_FROM
            WHERE e.feed_id = ?
              AND e.ext_read = 0
            ORDER BY e.published DESC, e.rowid DESC;
            """
        ).use { stmt ->
            stmt.bindText(1, feedId)
            return buildList {
                while (stmt.step()) {
                    add(statementToEntriesAdapterRow(stmt))
                }
            }
        }
    }

    /**
     * Returns unread, non-bookmarked entries belonging to any feed whose id
     * appears in [feedIds]. Used by the tag entries screen to surface
     * articles from every feed that has been tagged with the active tag.
     * Returns an empty list when [feedIds] is empty so we don't issue a
     * query that would match every entry.
     */
    suspend fun selectUnreadByFeedIds(feedIds: List<String>): List<EntriesAdapterRow> {
        if (feedIds.isEmpty()) return emptyList()

        data class OrderedRow(val row: EntriesAdapterRow, val rowid: Long)

        val rows = mutableListOf<OrderedRow>()
        feedIds.distinct().chunked(SQL_VARIABLE_CHUNK_SIZE).forEach { chunk ->
            val placeholders = chunk.joinToString(",") { "?" }
            conn.prepare(
                """
                SELECT $LIST_COLUMNS, e.rowid
                $LIST_FROM
                WHERE e.feed_id IN ($placeholders)
                  AND e.ext_read = 0 AND e.ext_bookmarked = 0
                ORDER BY e.published DESC, e.rowid DESC;
                """
            ).use { stmt ->
                chunk.forEachIndexed { index, feedId ->
                    stmt.bindText(index + 1, feedId)
                }
                while (stmt.step()) {
                    rows += OrderedRow(statementToEntriesAdapterRow(stmt), stmt.getLong(12))
                }
            }
        }

        // Each chunk is ordered internally; merge the chunks back into one
        // published-descending list, keeping the rowid tiebreaker global.
        return rows
            .sortedWith(
                compareByDescending<OrderedRow> { it.row.published }
                    .thenByDescending { it.rowid },
            )
            .map { it.row }
    }

    suspend fun selectUnread(): List<EntriesAdapterRow> {
        conn.prepare(
            """
            SELECT $LIST_COLUMNS
            $LIST_FROM
            WHERE e.ext_read = 0 AND e.ext_bookmarked = 0
            ORDER BY e.published DESC, e.rowid DESC;
            """
        ).use { stmt ->
            return buildList {
                while (stmt.step()) {
                    add(statementToEntriesAdapterRow(stmt))
                }
            }
        }
    }

    /**
     * Unread counts for every feed that has any, keyed by feed id. The feed
     * list used to run one `selectByFeedId` per row and count in Kotlin, which
     * loaded every entry of every feed (with its summary) just to discard it.
     * Feeds with no unread entries are absent from the map; callers default to
     * zero.
     */
    suspend fun selectUnreadCountsByFeedId(): Map<String, Int> {
        conn.prepare(
            """
            SELECT e.feed_id, COUNT(*)
            FROM entry e
            JOIN feed f ON f.id = e.feed_id
            WHERE e.ext_read = 0
            GROUP BY e.feed_id;
            """
        ).use { stmt ->
            return buildMap {
                while (stmt.step()) {
                    put(stmt.getText(0), stmt.getInt(1))
                }
            }
        }
    }

    suspend fun selectUnreadCount(): Int {
        conn.prepare(
            """
            SELECT COUNT(*)
            FROM entry e
            JOIN feed f ON f.id = e.feed_id
            WHERE e.ext_read = 0 AND e.ext_bookmarked = 0;
            """
        ).use { stmt ->
            return if (stmt.step()) stmt.getInt(0) else 0
        }
    }

    suspend fun selectBookmarked(): List<EntriesAdapterRow> {
        conn.prepare(
            """
            SELECT $LIST_COLUMNS
            $LIST_FROM
            WHERE e.ext_bookmarked = 1
            ORDER BY e.published DESC, e.rowid DESC;
            """
        ).use { stmt ->
            return buildList {
                while (stmt.step()) {
                    add(statementToEntriesAdapterRow(stmt))
                }
            }
        }
    }

    suspend fun selectBookmarkedCount(): Int {
        conn.prepare(
            """
            SELECT COUNT(*)
            FROM entry e
            JOIN feed f ON f.id = e.feed_id
            WHERE e.ext_bookmarked = 1;
            """
        ).use { stmt ->
            return if (stmt.step()) stmt.getInt(0) else 0
        }
    }

    suspend fun selectCount(): Long {
        conn.prepare("SELECT COUNT(*) FROM entry;").use { stmt ->
            return if (stmt.step()) stmt.getLong(0) else 0L
        }
    }

    suspend fun updateReadAndReadSynced(id: String, extRead: Boolean, extReadSynced: Boolean) {
        conn.prepare("UPDATE entry SET ext_read = ?, ext_read_synced = ? WHERE id = ?;")
            .use { stmt ->
                stmt.bindInt(1, if (extRead) 1 else 0)
                stmt.bindInt(2, if (extReadSynced) 1 else 0)
                stmt.bindText(3, id)
                stmt.step()
            }
    }

    suspend fun updateBookmarkedAndBookmarkedSynced(
        id: String,
        extBookmarked: Boolean,
        extBookmarkedSynced: Boolean
    ) {
        conn.prepare("UPDATE entry SET ext_bookmarked = ?, ext_bookmarked_synced = ? WHERE id = ?;")
            .use { stmt ->
                stmt.bindInt(1, if (extBookmarked) 1 else 0)
                stmt.bindInt(2, if (extBookmarkedSynced) 1 else 0)
                stmt.bindText(3, id)
                stmt.step()
            }
    }

    /**
     * One entry whose read or bookmark state has not reached the server yet.
     * [value] is the state to push, not the state the server holds.
     */
    data class UnsyncedState(val id: String, val value: Boolean)

    /**
     * The entries whose read state the server has not been told about.
     *
     * The predicate is a literal `0` rather than a parameter so it matches
     * [UNSYNCED_READ_INDEX]'s partial condition (see there); the pushed value
     * comes from the row, so one call serves both the "mark read" and "mark
     * unread" groups. Only the two columns the push needs are read: the full
     * row — summary included — used to be materialised and sorted for it.
     */
    suspend fun selectUnsyncedReadStates(): List<UnsyncedState> {
        conn.prepare("SELECT id, ext_read FROM entry WHERE ext_read_synced = 0;").use { stmt ->
            return buildList {
                while (stmt.step()) {
                    add(UnsyncedState(id = stmt.getText(0), value = stmt.getInt(1) == 1))
                }
            }
        }
    }

    /** The bookmark half of [selectUnsyncedReadStates]. */
    suspend fun selectUnsyncedBookmarkStates(): List<UnsyncedState> {
        conn.prepare("SELECT id, ext_bookmarked FROM entry WHERE ext_bookmarked_synced = 0;").use { stmt ->
            return buildList {
                while (stmt.step()) {
                    add(UnsyncedState(id = stmt.getText(0), value = stmt.getInt(1) == 1))
                }
            }
        }
    }

    suspend fun updateOgImageChecked(extOgImageChecked: Boolean, id: String) {
        conn.prepare("UPDATE entry SET ext_og_image_checked = ? WHERE id = ?;").use { stmt ->
            stmt.bindInt(1, if (extOgImageChecked) 1 else 0)
            stmt.bindText(2, id)
            stmt.step()
        }
    }

    suspend fun updateOgLog(extOgLog: String, id: String) {
        conn.prepare("UPDATE entry SET ext_og_log = ? WHERE id = ?;").use { stmt ->
            stmt.bindText(1, extOgLog)
            stmt.bindText(2, id)
            stmt.step()
        }
    }

    /**
     * The OG-fetch log of one entry, or null when the entry is gone.
     *
     * Reads only this column: the fetcher appends several lines per entry, and
     * selecting the whole row would drag `content_text` — the entire article
     * body — across for a field that is a few JSON objects long.
     */
    suspend fun selectOgLog(id: String): String? {
        conn.prepare("SELECT ext_og_log FROM entry WHERE id = ?;").use { stmt ->
            stmt.bindText(1, id)
            return if (stmt.step()) stmt.getText(0) else null
        }
    }

    suspend fun updateOgImage(
        extOgImageUrl: String,
        extOgImageFetchedAt: Instant,
        id: String
    ) {
        conn.prepare("UPDATE entry SET ext_og_image_url = ?, ext_og_image_fetched_at = ?, ext_og_image_checked = 1 WHERE id = ?;")
            .use { stmt ->
                stmt.bindText(1, extOgImageUrl)
                stmt.bindText(2, extOgImageFetchedAt.toDbString())
                stmt.bindText(3, id)
                stmt.step()
            }
    }

    /**
     * Returns the number of entries whose `ext_og_image_fetched_at` is greater
     * than [since] (and not the empty default). Used by the entries view to
     * poll for newly-downloaded OG images without subscribing to a callback.
     */
    suspend fun countByOgImageFetchedAfter(since: Instant): Long {
        conn.prepare(
            """
            SELECT COUNT(*) FROM entry
            WHERE ext_og_image_fetched_at > ? AND ext_og_image_fetched_at != ''
            """,
        ).use { stmt ->
            stmt.bindText(1, since.toDbString())
            return if (stmt.step()) stmt.getLong(0) else 0L
        }
    }

    /**
     * Marks [id]'s read state as delivered to the server, but only while the
     * row still holds the [extRead] value that was pushed. If an entry action
     * flips the state while the request is in flight, the row stays pending so
     * the next push sends the new value; without this check that newer value
     * would be marked as already synced and the following pull would revert
     * it to the server's older state.
     */
    suspend fun markReadSyncedIfUnchanged(id: String, extRead: Boolean) {
        conn.prepare("UPDATE entry SET ext_read_synced = 1 WHERE id = ? AND ext_read = ?;")
            .use { stmt ->
                stmt.bindText(1, id)
                stmt.bindInt(2, if (extRead) 1 else 0)
                stmt.step()
            }
    }

    /**
     * Marks [id]'s bookmark state as delivered to the server, but only while
     * the row still holds the [extBookmarked] value that was pushed. See
     * [markReadSyncedIfUnchanged] for why the check matters.
     */
    suspend fun markBookmarkedSyncedIfUnchanged(id: String, extBookmarked: Boolean) {
        conn.prepare("UPDATE entry SET ext_bookmarked_synced = 1 WHERE id = ? AND ext_bookmarked = ?;")
            .use { stmt ->
                stmt.bindText(1, id)
                stmt.bindInt(2, if (extBookmarked) 1 else 0)
                stmt.step()
            }
    }

    /**
     * Deletes a feed's entries. Callers must delete the links first
     * ([org.vestifeed.db.table.LinkTable.deleteForFeed] removes the feed's own
     * links and its entries' in one statement): `link.entry_id` references
     * these rows with no `ON DELETE CASCADE`, so a delete that runs before it
     * trips the foreign key. `entry.feed_id` has no foreign key at all, so
     * nothing enforces the order.
     */
    suspend fun deleteByFeedId(feedId: String) {
        conn.prepare("DELETE FROM entry WHERE feed_id = ?").use { stmt ->
            stmt.bindText(1, feedId)
            stmt.step()
        }
    }

    suspend fun deleteAll() {
        conn.execSQL("DELETE FROM entry")
    }

    /**
     * One pending OG-image job: an unchecked entry. Per-feed previews-
     * disabled rows are filtered out at the SQL level, so the fetcher
     * never needs to re-check this candidate against the per-feed
     * setting — it can hand every row straight to the network path.
     */
    data class OgImageCandidate(
        val id: String,
        val title: String,
        val extOpenGraphImageLog: String,
        /**
         * The feed's per-feed preview override: `true`/`false` wins over the
         * global setting, `null` follows it. Carried through so the planner
         * can honour an explicit per-feed "show" even when the global toggle
         * is off.
         */
        val extShowPreviewImages: Boolean? = null,
    )

    /**
     * Returns up to [limit] entries that have not yet been checked for an
     * OG image, skipping rows whose feed has `ext_show_preview_images = 0`
     * (an explicit per-feed "hide" — only the `null` "follow global" and
     * the explicit `1` cases reach the fetcher). The filter is at the SQL
     * level so the loop doesn't repeatedly load, log, and re-query the
     * same per-feed-hidden rows every iteration. Rows are left
     * `ext_og_image_checked = 0` here, so flipping the per-feed toggle on
     * later will surface them on the next iteration.
     *
     * Only entries that already have an `Alternate` link are returned. Sync
     * inserts an entry and its links in separate statements, so an entry can
     * briefly exist before its HTML URL does; selecting it then would find no
     * link, terminally mark it checked, and lose the image forever. Waiting
     * for the link avoids that race (an entry with no alternate link can't
     * have an OG image fetched anyway).
     *
     * Inner-joined on `feed`, so an entry whose feed has been deleted
     * (orphan) is silently dropped — which is the right behaviour, since
     * the OG fetcher can't resolve a `link` row for it either.
     */
    suspend fun selectPendingOgImageEntries(
        limit: Long,
        globalShowPreviewImages: Boolean = true,
    ): List<OgImageCandidate> {
        conn.prepare(
            """
            SELECT e.id, e.title, e.ext_og_log, f.ext_show_preview_images
            FROM entry e
            JOIN feed f ON f.id = e.feed_id
            WHERE e.ext_og_image_checked = 0
              AND (
                  f.ext_show_preview_images = 1
                  OR (f.ext_show_preview_images IS NULL AND ? = 1)
              )
              AND EXISTS (
                  SELECT 1 FROM link l
                  WHERE l.entry_id = e.id AND l.rel = 'Alternate'
              )
            ORDER BY e.published DESC, e.rowid DESC
            LIMIT ?
            """
        ).use { stmt ->
            stmt.bindInt(1, if (globalShowPreviewImages) 1 else 0)
            stmt.bindLong(2, limit)
            return buildList {
                while (stmt.step()) {
                    add(
                        OgImageCandidate(
                            id = stmt.getText(0),
                            title = stmt.getText(1),
                            extOpenGraphImageLog = stmt.getText(2),
                            extShowPreviewImages = stmt.getBoolOrNull(3),
                        )
                    )
                }
            }
        }
    }

    /**
     * Maps one row of [LIST_COLUMNS], positionally. The index order below is
     * the column order above; both are private to this file and only change
     * together.
     */
    private fun statementToEntriesAdapterRow(stmt: SQLiteStatement): EntriesAdapterRow {
        return EntriesAdapterRow(
            id = stmt.getText(0),
            feedId = stmt.getText(1),
            extBookmarked = stmt.getInt(2) == 1,
            extOpenGraphImageUrl = stmt.getText(3),
            title = stmt.getText(4),
            feedTitle = stmt.getText(5),
            extShowPreviewImages = stmt.getBoolOrNull(6),
            published = stmt.getTextOrNull(7)?.toInstantOrNull() ?: Clock.System.now(),
            summary = stmt.getTextOrNull(8) ?: "",
            extRead = stmt.getInt(9) == 1,
            extOpenEntriesInBrowser = stmt.getInt(10) == 1,
            authorName = stmt.getText(11),
        )
    }

    private fun statementToSelectByQuery(stmt: SQLiteStatement): SelectByQuery {
        return SelectByQuery(
            id = stmt.getTextOrNull(0) ?: "",
            extBookmarked = stmt.getInt(10) == 1,
            extShowPreviewImages = stmt.getBoolOrNull(1),
            extOpenGraphImageUrl = stmt.getTextOrNull(2) ?: "",
            title = stmt.getTextOrNull(3) ?: "",
            feedTitle = stmt.getTextOrNull(4) ?: "",
            published = stmt.getTextOrNull(5)?.toInstantOrNull() ?: Clock.System.now(),
            summary = stmt.getTextOrNull(6) ?: "",
            extRead = stmt.getInt(7) == 1,
            extOpenEntriesInBrowser = stmt.getInt(8) == 1,
            authorName = stmt.getTextOrNull(9) ?: "",
        )
    }

    data class SelectByQuery(
        override val id: String,
        override val extBookmarked: Boolean,
        override val extShowPreviewImages: Boolean?,
        override val extOpenGraphImageUrl: String,
        override val title: String,
        override val feedTitle: String,
        override val published: Instant,
        override val authorName: String,
        override val summary: String?,
        override val extRead: Boolean,
        override val extOpenEntriesInBrowser: Boolean,
    ) : org.vestifeed.entries.EntryRowMappable

    suspend fun selectByQuery(query: String): List<SelectByQuery> {
        val searchQuery = "%${escapeLikePattern(query)}%"
        val sql = """
            SELECT e.id, f.ext_show_preview_images, e.ext_og_image_url,
                   e.title, f.title as feed_title, e.published,
                   e.summary, e.ext_read, f.ext_open_entries_in_browser, e.author_name,
                   e.ext_bookmarked
            FROM entry e
            JOIN feed f ON f.id = e.feed_id
            WHERE e.title LIKE ? ESCAPE '\'
               OR e.summary LIKE ? ESCAPE '\'
               OR e.content_text LIKE ? ESCAPE '\'
            ORDER BY e.published DESC, e.rowid DESC
            LIMIT 500
        """.trimIndent()

        return conn.prepare(sql).use { stmt ->
            stmt.bindText(1, searchQuery)
            stmt.bindText(2, searchQuery)
            stmt.bindText(3, searchQuery)
            buildList {
                while (stmt.step()) {
                    add(statementToSelectByQuery(stmt))
                }
            }
        }
    }

    /**
     * Escapes the characters `LIKE` treats specially — plus the escape
     * character itself — so searching for `100%` or `a_b` matches those
     * literals instead of every row.
     */
    private fun escapeLikePattern(query: String): String = buildString(query.length) {
        query.forEach { character ->
            when (character) {
                '\\', '%', '_' -> append('\\')
            }
            append(character)
        }
    }
}
