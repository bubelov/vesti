package org.vestifeed.backend

import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.sync.withLock
import org.vestifeed.db.Database
import org.vestifeed.db.table.TagTable
import org.vestifeed.util.toInstant

/**
 * The Miniflux sync algorithm: pulls feeds, categories and entries into the
 * local cache, and pushes local read/bookmark changes back.
 *
 * It works against [MinifluxApi] rather than a concrete transport, so the whole
 * algorithm can be driven by a fake in tests without a server, and the row
 * mapping it applies is [MinifluxMapping]'s.
 */
@OptIn(ExperimentalUuidApi::class)
internal class MinifluxSync(private val api: MinifluxApi, private val db: Database) {

    /**
     * A full sync, in the order the pieces depend on each other: feeds first
     * (categories need the feeds' category ids), then categories, then entries.
     *
     * The feeds are fetched once and handed to [syncCategories] instead of
     * being requested again there.
     */
    suspend fun sync(initial: Boolean) {
        val feeds = syncFeeds()
        syncCategories(feeds)
        syncEntries(initial)
    }

    /** Reconciles the local feed rows and their links. Returns the server's feeds. */
    private suspend fun syncFeeds(): List<MinifluxFeed> {
        val freshFeeds = api.getFeeds()
        val cachedFeeds = db.feed.selectAll()
        val freshFeedIds = freshFeeds.map { it.id }
        // Embedded feeds are keyed by URL, not by a Miniflux numeric id. They
        // can coexist in the local table after switching backends, so only the
        // Miniflux rows take part in the server-side reconcile.
        val cachedFeedIds = cachedFeeds.mapNotNull { it.id.toLongOrNull() }
        val deletedOnServerIds = cachedFeedIds.filterNot { freshFeedIds.contains(it) }
        if (deletedOnServerIds.isNotEmpty()) {
            db.transaction {
                deletedOnServerIds.forEach { id ->
                    val feedId = id.toString()
                    // A feed deleted on the server takes its entries with it.
                    // `entry.feed_id` has no foreign key, so nothing cascades;
                    // leaving them behind would keep orphan rows in the counts
                    // and the OG-image queue until a prune, and forever on a
                    // server without the ID-listing endpoint. Links go first
                    // because they reference the entries.
                    db.link.deleteForFeed(feedId)
                    db.entry.deleteByFeedId(feedId)
                    db.feedTag.deleteByFeedId(feedId)
                    db.feed.deleteById(feedId)
                }
            }
        }
        for (fresh in freshFeeds) {
            val feed = MinifluxMapping.toFeed(fresh)
            val freshLinks = MinifluxMapping.toFeedLinks(fresh)
            val cachedFeed = cachedFeeds.find { it.id == feed.id }
            if (cachedFeed == null) {
                db.feed.insertOrReplace(feed)
                db.link.insertForFeed(feed.id, freshLinks)
                continue
            }
            // The per-feed display overrides are the user's; the server does
            // not know about them, so they survive a pull.
            db.feed.insertOrReplace(
                feed.copy(
                    extOpenEntriesInBrowser = cachedFeed.extOpenEntriesInBrowser,
                    extShowPreviewImages = cachedFeed.extShowPreviewImages,
                ),
            )
            val cachedLinks = db.link.selectByFeedId(cachedFeed.id)
            val linksDeletedOnServer = cachedLinks.filter { c ->
                freshLinks.none { f -> c.href == f.href && c.rel == f.rel }
            }
            linksDeletedOnServer.forEach { db.link.deleteById(it.id!!) }
            // The upsert refreshes the metadata of the links that already
            // exist and leaves their playback state (`ext_*`) alone, so the
            // whole set can be written without copying cached values back.
            db.link.insertForFeed(feed.id, freshLinks)
        }
        return freshFeeds
    }

    /**
     * Reconcile remote Miniflux categories into the local [TagTable] /
     * [org.vestifeed.db.table.FeedTagTable]. Runs after [syncFeeds], whose result
     * it takes so the feed list is not requested twice.
     *
     * Remote categories are stored with `ext_source = 'miniflux'` and
     * `ext_miniflux_id` set; locally-created tags from an Embedded session are
     * kept (their source is `embedded`) because the Miniflux API has no concept
     * of "extra" tags per feed.
     *
     * If a category disappears upstream, the local [TagTable] row is removed
     * and the corresponding [org.vestifeed.db.table.FeedTagTable] rows go with
     * it (CASCADE).
     */
    private suspend fun syncCategories(freshFeeds: List<MinifluxFeed>) {
        val freshCategories = api.getCategories()
        val freshCategoryIds = freshCategories.map { it.id }
        val cachedTags = db.tag.selectAll()
        val remoteTags = cachedTags.filter { it.extSource == TagTable.Source.Miniflux }
        val cachedTagIds = remoteTags.mapNotNull { it.extMinifluxId }
        val deletedOnServerCategoryIds = cachedTagIds.filterNot { freshCategoryIds.contains(it) }

        db.transaction {
            deletedOnServerCategoryIds.forEach { minifluxId ->
                remoteTags.find { it.extMinifluxId == minifluxId }?.let { tag ->
                    db.feedTag.deleteByTagId(tag.id)
                    db.tag.deleteById(tag.id)
                }
            }

            val currentTags = db.tag.selectAll()
            val byMinifluxId = currentTags
                .filter { it.extSource == TagTable.Source.Miniflux && it.extMinifluxId != null }
                .associateBy { it.extMinifluxId!! }
            val byName = currentTags.associateBy { it.name }.toMutableMap()
            for (fresh in freshCategories) {
                val existing = byMinifluxId[fresh.id]
                val tag = if (existing == null) {
                    // A tag with this name may already exist locally (for
                    // example one created during an Embedded session). The
                    // `name` column is unique, so adopt that row instead of
                    // failing the whole sync on an insert conflict.
                    byName[fresh.title]?.takeIf {
                        it.extSource == TagTable.Source.Embedded || it.extMinifluxId == null
                    }?.let { sameName ->
                        sameName.copy(
                            name = fresh.title,
                            extSource = TagTable.Source.Miniflux,
                            extMinifluxId = fresh.id,
                        )
                    } ?: TagTable.Tag(
                        id = Uuid.random().toString(),
                        name = fresh.title,
                        extSource = TagTable.Source.Miniflux,
                        extMinifluxId = fresh.id,
                    )
                } else {
                    existing.copy(name = fresh.title)
                }
                db.tag.insertOrReplace(tag)
                existing?.let { byName.remove(it.name) }
                byName[tag.name] = tag
            }
        }

        val allTags = db.tag.selectAll()
        val byMinifluxId = allTags
            .filter { it.extSource == TagTable.Source.Miniflux && it.extMinifluxId != null }
            .associateBy { it.extMinifluxId!! }
        val minifluxTagIds = byMinifluxId.values.mapTo(HashSet()) { it.id }

        db.transaction {
            for (fresh in freshFeeds) {
                val feedId = fresh.id.toString()
                val desiredTagId = fresh.categoryId?.let { byMinifluxId[it]?.id }
                // Only the feed's Miniflux category mirror is reconciled here.
                // Associations with locally-created tags must survive a sync:
                // the server has no concept of them and never sends them back.
                val current = db.feedTag.selectTagIdsByFeedId(feedId)
                for (tagId in current) {
                    if (tagId in minifluxTagIds && tagId != desiredTagId) {
                        db.feedTag.delete(feedId, tagId)
                    }
                }
                if (desiredTagId != null) {
                    db.feedTag.insert(feedId, desiredTagId)
                }
            }
        }
    }

    /**
     * Sends the local read/bookmark state that has not reached the server yet.
     * A single entry action only needs this — one request for the read entries
     * (plus one per bookmarked entry) — instead of re-fetching every feed,
     * category and changed entry like [syncEntries] does.
     *
     * Runs under [Database.pendingPushMutex] so a full sync's push and an entry
     * action's `Sync.pushInBackground` cannot put two requests for the same
     * entry in flight: the one that arrives last must carry the newer state.
     */
    suspend fun pushPendingChanges() {
        db.pendingPushMutex.withLock { pushPendingChangesLocked() }
    }

    private suspend fun pushPendingChangesLocked() {
        val unsyncedEntries = db.entry.selectUnsyncedReadStates()
        val unsyncedReadEntries = unsyncedEntries.filter { it.value }
        val unsyncedUnreadEntries = unsyncedEntries.filter { !it.value }

        if (unsyncedReadEntries.isNotEmpty()) {
            api.markEntriesAsRead(
                entryIds = unsyncedReadEntries.map { it.id },
                read = true,
            )

            db.transaction {
                unsyncedReadEntries.forEach {
                    db.entry.markReadSyncedIfUnchanged(it.id, extRead = true)
                }
            }
        }

        if (unsyncedUnreadEntries.isNotEmpty()) {
            api.markEntriesAsRead(
                entryIds = unsyncedUnreadEntries.map { it.id },
                read = false,
            )

            db.transaction {
                unsyncedUnreadEntries.forEach {
                    db.entry.markReadSyncedIfUnchanged(it.id, extRead = false)
                }
            }
        }

        val notSyncedEntries = db.entry.selectUnsyncedBookmarkStates()
        val notSyncedBookmarkedEntries =
            notSyncedEntries.filter { it.value }
        val notSyncedNotBookmarkedEntries =
            notSyncedEntries.filterNot { it.value }

        if (notSyncedBookmarkedEntries.isNotEmpty()) {
            api.markEntriesAsBookmarked(
                entryIds = notSyncedBookmarkedEntries.map { it.id },
                bookmarked = true,
            )

            db.transaction {
                notSyncedBookmarkedEntries.forEach {
                    db.entry.markBookmarkedSyncedIfUnchanged(it.id, extBookmarked = true)
                }
            }
        }

        if (notSyncedNotBookmarkedEntries.isNotEmpty()) {
            api.markEntriesAsBookmarked(
                entryIds = notSyncedNotBookmarkedEntries.map { it.id },
                bookmarked = false,
            )

            db.transaction {
                notSyncedNotBookmarkedEntries.forEach {
                    db.entry.markBookmarkedSyncedIfUnchanged(it.id, extBookmarked = false)
                }
            }
        }
    }

    private suspend fun syncEntries(initial: Boolean) {
        if (initial) {
            val startedAt = wholeSecond(Clock.System.now()).toString()
            syncStarredEntries()
            syncUnreadEntries()
            db.conf.update { it.copy(minifluxIncrementalSyncTimestamp = startedAt) }
        } else {
            pushPendingChanges()
            syncChangedEntries()
        }
    }

    /**
     * Pulls the entries whose `changed_at` is after the stored cursor.
     *
     * `changed_after` is second-granular on the wire: Miniflux compares
     * `changed_at > time.Unix(seconds, 0)`, so an instant cursor cannot say
     * "this second is done" — every entry sharing its second comes back
     * anyway. The cursor is therefore kept at a whole second, and a pull
     * re-reads the entries that share it; the writes are idempotent, so the
     * only cost is rewriting that one second. Advancing the cursor to the exact
     * `changed_at` instead made the rows of the cursor's second look older than
     * the cursor and drop out: a feed imported by Miniflux inserts hundreds of
     * rows per second, which is how a 368-entry feed could show up with 300.
     *
     * A second can also hold more rows than one page can carry. The cursor
     * cannot page within it, so a full page that stays inside the cursor's
     * second is walked with `offset`.
     */
    private suspend fun syncChangedEntries() {
        val stored = db.conf.select().minifluxIncrementalSyncTimestamp
        var changedAfter = wholeSecond(stored?.toInstant() ?: Clock.System.now())
        var offset = 0L
        while (true) {
            val currentBatch = api.getEntriesChangedAfter(
                changedAfter = changedAfter,
                limit = MinifluxApi.MAX_PAGE_SIZE,
                offset = offset,
            )
            if (currentBatch.isEmpty()) {
                break
            }
            val rows = currentBatch.map(MinifluxMapping::toEntry)
            val maxUpdated = rows.maxOf { it.first.updated }
            val newChangedAfter = wholeSecond(maxUpdated)
            val movedOn = newChangedAfter > changedAfter
            val fullPage = currentBatch.size >= MinifluxApi.MAX_PAGE_SIZE.toInt()
            // If a full page ends exactly on a whole second, more rows may
            // share that same `changed_at` second. Moving the cursor to it
            // would make the next request (which filters strictly after the
            // cursor second) skip those rows, so keep paging the current
            // window until a later/fractional row or the final short page
            // proves that second is complete.
            val cursorMoved = movedOn && (!fullPage || maxUpdated > newChangedAfter)
            db.transaction {
                rows.forEach {
                    db.entry.insertOrReplace(listOf(it.first))
                    db.link.reconcileForEntry(it.first.id, it.second)
                }
                if (cursorMoved) {
                    db.conf.update {
                        it.copy(minifluxIncrementalSyncTimestamp = newChangedAfter.toString())
                    }
                }
            }
            if (!fullPage) {
                // The server returned everything it has after the cursor.
                break
            }
            if (cursorMoved) {
                // A row in a later second proves the window up to it was
                // walked, so the cursor can move on. The `offset` belonged to
                // the old window; the next request starts that second over,
                // which is what keeps a row inserted there meanwhile visible.
                changedAfter = newChangedAfter
                offset = 0
            } else {
                offset += currentBatch.size
            }
        }
    }

    /** Drops the sub-second part: `changed_after` only carries seconds. */
    private fun wholeSecond(instant: Instant): Instant =
        Instant.fromEpochSeconds(instant.epochSeconds)

    private suspend fun syncUnreadEntries() {
        val freshEntries = api.getUnreadEntries().map(MinifluxMapping::toEntry)
        db.transaction {
            freshEntries.forEach {
                db.entry.insertOrReplace(listOf(it.first))
                db.link.reconcileForEntry(it.first.id, it.second)
            }
        }
    }

    private suspend fun syncStarredEntries() {
        val freshEntries = api.getStarredEntries().map(MinifluxMapping::toEntry)
        db.transaction {
            freshEntries.forEach {
                db.entry.insertOrReplace(listOf(it.first))
                db.link.reconcileForEntry(it.first.id, it.second)
            }
        }
    }
}
