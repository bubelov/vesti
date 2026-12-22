package org.vestifeed.backend

import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.vestifeed.db.Database
import org.vestifeed.db.entry
import org.vestifeed.db.table.ConfTable
import org.vestifeed.db.table.TagTable
import org.vestifeed.db.testDb
import org.vestifeed.util.toUrl

/**
 * The backend and sync layer: what a sync does to the local database, driven by
 * a [FakeMinifluxApi]. The HTTP side is covered by [MinifluxHttpApiTest] and the
 * DTO-to-row mapping by [MinifluxMappingTest].
 */
class MinifluxTest {

    private lateinit var db: Database

    @Before
    fun before() {
        db = testDb()
    }

    @Test
    fun syncFeedsStoresFeedsAndTheirLinks() = runBlocking {
        val api = object : FakeMinifluxApi() {
            override suspend fun getFeeds() = listOf(
                MinifluxFeed(
                    id = 1,
                    title = "feed 1",
                    feedUrl = "https://bubelov.com/index.xml",
                    siteUrl = "https://bubelov.com/",
                    categoryId = null,
                ),
            )

            override suspend fun getCategories() = emptyList<MinifluxCategory>()
            override suspend fun getUnreadEntries() = emptyList<MinifluxEntry>()
            override suspend fun getStarredEntries() = emptyList<MinifluxEntry>()
        }

        val backend = Miniflux(api, db)
        backend.sync(initial = true)

        val cached = db.feed.selectAll().single()
        assertEquals("1", cached.id)
        assertEquals("feed 1", cached.title)

        val links = db.link.selectByFeedId("1")
        assertEquals(2, links.size)
        assertNotNull(links.singleOrNull { it.href == "https://bubelov.com/index.xml" })
        assertNotNull(links.singleOrNull { it.href == "https://bubelov.com/" })

        // A second sync refreshes the same links instead of duplicating them.
        backend.sync(initial = true)
        assertEquals(2, db.link.selectByFeedId("1").size)
    }

    /**
     * A feed that disappears from the server takes its entries with it locally.
     * They are hidden from the lists by the feed join, but they would still
     * count in the per-feed unread badges (which do not join) and sit in the
     * OG-image queue, and a server without the ID-listing endpoint would never
     * prune them.
     */
    @Test
    fun syncRemovesTheEntriesOfAFeedDeletedOnTheServer() = runBlocking {
        var feeds = listOf(
            MinifluxFeed(
                id = 1,
                title = "feed 1",
                feedUrl = "https://bubelov.com/index.xml",
                siteUrl = "https://bubelov.com/",
                categoryId = null,
            ),
        )
        var entries = listOf(
            minifluxEntry(id = 42).copy(url = "https://bubelov.com/article"),
        )

        val api = object : FakeMinifluxApi() {
            override suspend fun getFeeds() = feeds
            override suspend fun getCategories() = emptyList<MinifluxCategory>()
            override suspend fun getUnreadEntries() = entries
            override suspend fun getStarredEntries() = emptyList<MinifluxEntry>()
        }

        val backend = Miniflux(api, db)
        backend.sync(initial = true)
        assertEquals(1L, db.entry.selectCount())
        assertTrue(db.link.selectByEntryId("42").isNotEmpty())

        feeds = emptyList()
        entries = emptyList()
        backend.sync(initial = true)

        assertTrue(db.feed.selectAll().isEmpty())
        assertEquals(0L, db.entry.selectCount())
        assertTrue(db.link.selectByEntryId("42").isEmpty())
    }

    /**
     * The feed list used to be fetched twice per sync (once for the feeds, once
     * by the category reconcile). One request is enough: the reconcile reuses
     * what the feed sync already pulled.
     */
    @Test
    fun syncRequestsTheFeedListOnlyOnce() = runBlocking {
        var feedRequests = 0
        val api = object : FakeMinifluxApi() {
            override suspend fun getFeeds(): List<MinifluxFeed> {
                feedRequests++
                return listOf(
                    MinifluxFeed(
                        id = 1,
                        title = "feed 1",
                        feedUrl = "https://example.com/feed.xml",
                        siteUrl = "https://example.com/",
                        categoryId = 42L,
                    ),
                )
            }

            override suspend fun getCategories() =
                listOf(MinifluxCategory(id = 42L, title = "Tech"))

            override suspend fun getUnreadEntries() = emptyList<MinifluxEntry>()
            override suspend fun getStarredEntries() = emptyList<MinifluxEntry>()
        }

        Miniflux(api, db).sync(initial = true)

        assertEquals(1, feedRequests)
    }

    @Test
    fun syncCategories_createsTagsAndAssociatesFeeds() = runBlocking {
        val api = object : FakeMinifluxApi() {
            override suspend fun getFeeds() = listOf(
                MinifluxFeed(
                    id = 1,
                    title = "feed 1",
                    feedUrl = "https://example.com/feed.xml",
                    siteUrl = "https://example.com/",
                    categoryId = 42L,
                ),
            )

            override suspend fun getCategories() = listOf(
                MinifluxCategory(id = 42L, title = "Tech"),
                MinifluxCategory(id = 99L, title = "News"),
            )

            override suspend fun getUnreadEntries() = emptyList<MinifluxEntry>()
            override suspend fun getStarredEntries() = emptyList<MinifluxEntry>()
        }

        Miniflux(api, db).sync(initial = true)

        val tags = db.tag.selectAll()
        assertEquals(2, tags.size)
        val tech = tags.single { it.extMinifluxId == 42L }
        assertEquals("Tech", tech.name)
        assertEquals(TagTable.Source.Miniflux, tech.extSource)

        // The tag id is a runtime-generated UUID, so the association is checked
        // through the tag that points at category 42.
        assertEquals(listOf(tech.id), db.feedTag.selectTagIdsByFeedId("1"))
    }

    @Test
    fun syncCategories_removesDeletedCategories() = runBlocking {
        val freshFeed = MinifluxFeed(
            id = 1,
            title = "feed 1",
            feedUrl = "https://example.com/feed.xml",
            siteUrl = "https://example.com/",
            categoryId = 42L,
        )
        var currentCategories = listOf(
            MinifluxCategory(id = 42L, title = "Tech"),
            MinifluxCategory(id = 99L, title = "News"),
        )

        val api = object : FakeMinifluxApi() {
            override suspend fun getFeeds() = listOf(freshFeed)
            override suspend fun getCategories() = currentCategories
            override suspend fun getUnreadEntries() = emptyList<MinifluxEntry>()
            override suspend fun getStarredEntries() = emptyList<MinifluxEntry>()
        }
        val backend = Miniflux(api, db)

        backend.sync(initial = true)
        assertEquals(2, db.tag.selectAll().size)

        // The user removed category 99 on the server.
        currentCategories = listOf(MinifluxCategory(id = 42L, title = "Tech"))
        backend.sync(initial = true)

        assertEquals(1, db.tag.selectAll().size)
        assertEquals(42L, db.tag.selectAll().single().extMinifluxId)
    }

    /**
     * Incremental sync advances the cursor after storing changed entries, and
     * it does so by calling `conf.update` from inside the entries transaction.
     * That nested transaction is what used to fail with "cannot start a
     * transaction within a transaction" right after a user marked an entry
     * read (which triggers a background sync).
     */
    @Test
    fun syncIncrementalStoresChangedEntriesAndAdvancesCursor() = runBlocking {
        db.conf.insert(
            ConfTable.defaultConf().copy(
                backend = ConfTable.Backend.Miniflux,
                minifluxUrl = "http://localhost",
                minifluxToken = "token",
                minifluxIncrementalSyncTimestamp = "2024-01-01T00:00:00Z",
            ),
        )

        val api = object : FakeMinifluxApi() {
            override suspend fun getFeeds() = emptyList<MinifluxFeed>()
            override suspend fun getCategories() = emptyList<MinifluxCategory>()
            override suspend fun getEntriesChangedAfter(
                changedAfter: Instant,
                limit: Long,
                offset: Long,
            ) = listOf(
                minifluxEntry(
                    id = 42,
                    status = MinifluxEntryStatus.UNREAD,
                    changedAt = Instant.parse("2024-01-02T00:00:00Z"),
                ),
            )
        }

        Miniflux(api, db).sync(initial = false)

        assertEquals("42", db.entry.selectById("42")?.id)
        assertEquals(
            "2024-01-02T00:00:00Z",
            db.conf.select().minifluxIncrementalSyncTimestamp,
        )
    }

    /**
     * A pull re-sends an entry's links. An enclosure that disappeared upstream
     * must be removed locally, otherwise it keeps appearing in Podcasts.
     */
    @Test
    fun syncIncrementalReconcilesEntryLinks() = runBlocking {
        db.conf.insert(
            ConfTable.defaultConf().copy(
                backend = ConfTable.Backend.Miniflux,
                minifluxUrl = "http://localhost",
                minifluxToken = "token",
                minifluxIncrementalSyncTimestamp = "2024-01-01T00:00:00Z",
            ),
        )

        fun dto(enclosureUrl: String, changedAt: Instant) = minifluxEntry(
            id = 42,
            changedAt = changedAt,
        ).copy(
            url = "https://example.com/article",
            enclosures = listOf(
                MinifluxEnclosure(
                    id = 1,
                    url = enclosureUrl,
                    mimeType = "audio/mpeg",
                    size = 10,
                ),
            ),
        )

        var currentEntry = dto(
            enclosureUrl = "https://example.com/old.mp3",
            changedAt = Instant.parse("2024-01-02T00:00:00Z"),
        )

        val api = object : FakeMinifluxApi() {
            override suspend fun getFeeds() = emptyList<MinifluxFeed>()
            override suspend fun getCategories() = emptyList<MinifluxCategory>()
            override suspend fun getEntriesChangedAfter(
                changedAfter: Instant,
                limit: Long,
                offset: Long,
            ) = listOf(currentEntry)
        }

        val backend = Miniflux(api, db)
        backend.sync(initial = false)
        assertEquals(
            setOf("https://example.com/article", "https://example.com/old.mp3"),
            db.link.selectByEntryId("42").map { it.href }.toSet(),
        )

        currentEntry = dto(
            enclosureUrl = "https://example.com/new.mp3",
            changedAt = Instant.parse("2024-01-03T00:00:00Z"),
        )
        backend.sync(initial = false)

        assertEquals(
            setOf("https://example.com/article", "https://example.com/new.mp3"),
            db.link.selectByEntryId("42").map { it.href }.toSet(),
        )
    }

    /**
     * Miniflux answers `changed_after` with `changed_at > time.Unix(seconds, 0)`,
     * so an entry that shares the cursor's second is returned no matter where
     * inside that second the cursor points. The pull must therefore keep those
     * rows instead of deciding they are older than the cursor and dropping
     * them: importing a feed writes its entries back to back, so the tail of
     * the import shares the second the cursor lands in.
     *
     * The shape below is the reported one: a 368-entry feed whose last 70 rows
     * were written in the second that the first 298 rows ended in, which used
     * to leave the feed with 300 entries.
     */
    @Test
    fun syncIncrementalKeepsTheTailThatSharesTheCursorsSecond() = runBlocking {
        db.conf.insert(
            ConfTable.defaultConf().copy(
                backend = ConfTable.Backend.Miniflux,
                minifluxUrl = "http://localhost",
                minifluxToken = "token",
                minifluxIncrementalSyncTimestamp = "2024-01-01T00:00:00Z",
            ),
        )

        val importStart = Instant.parse("2024-01-02T00:00:00Z")
        val entries = (0 until 368).map { index ->
            val changedAt = if (index < 298) {
                importStart + (index * 3 + 1).milliseconds
            } else {
                // The import crossed into the next second after row 298.
                importStart + 1.seconds + ((index - 298) * 3).milliseconds
            }
            minifluxEntry(id = index + 1L, changedAt = changedAt)
        }
        val api = ChangedEntriesApi(entries)

        Miniflux(api, db).sync(initial = false)

        assertEquals(368L, db.entry.selectCount())
        assertEquals(
            368,
            entries.count { db.entry.selectById(it.id.toString()) != null },
        )
        // The cursor is a whole second: `changed_after` cannot carry more.
        assertEquals("2024-01-02T00:00:01Z", db.conf.select().minifluxIncrementalSyncTimestamp)

        // The next pull re-reads that second and must not lose anything.
        Miniflux(api, db).sync(initial = false)
        assertEquals(368L, db.entry.selectCount())
    }

    /**
     * A second can hold more rows than one page carries. The cursor cannot page
     * inside a second, so the pull walks it with `offset` instead of asking for
     * a page larger than the API's 1000-row ceiling.
     */
    @Test
    fun syncIncrementalPagesThroughASecondBiggerThanOnePage() = runBlocking {
        db.conf.insert(
            ConfTable.defaultConf().copy(
                backend = ConfTable.Backend.Miniflux,
                minifluxUrl = "http://localhost",
                minifluxToken = "token",
                minifluxIncrementalSyncTimestamp = "2024-01-01T00:00:00Z",
            ),
        )

        val changedAt = Instant.parse("2024-01-02T00:00:00Z") + 500.milliseconds
        val entries = (1L..1_200L).map { id -> minifluxEntry(id = id, changedAt = changedAt) }
        val api = ChangedEntriesApi(entries)

        Miniflux(api, db).sync(initial = false)

        assertEquals(1_200L, db.entry.selectCount())
    }

    @Test
    fun syncIncrementalPagesThroughANewWholeSecondBiggerThanOnePage() = runBlocking {
        db.conf.insert(
            ConfTable.defaultConf().copy(
                backend = ConfTable.Backend.Miniflux,
                minifluxUrl = "http://localhost",
                minifluxToken = "token",
                minifluxIncrementalSyncTimestamp = "2024-01-01T00:00:00Z",
            ),
        )

        // Every row has the exact whole-second timestamp the cursor advances
        // to. Moving to it after the first page would make the strict
        // `changed_at > cursor` filter drop the rest of this second.
        val changedAt = Instant.parse("2024-01-02T00:00:00Z")
        val entries = (1L..1_200L).map { id -> minifluxEntry(id = id, changedAt = changedAt) }
        val api = ChangedEntriesApi(entries)

        Miniflux(api, db).sync(initial = false)

        assertEquals(1_200L, db.entry.selectCount())
        assertEquals(
            "2024-01-02T00:00:00Z",
            db.conf.select().minifluxIncrementalSyncTimestamp,
        )
    }

    /**
     * A push sends only the entries whose local state has not reached the
     * server, with their absolute value — no feed or category re-fetch.
     */
    @Test
    fun pushPendingChangesSendsOnlyThePendingEntryUpdates() = runBlocking {
        db.entry.insertOrReplace(
            listOf(
                entry().copy(id = "42", extRead = true, extReadSynced = false),
                entry().copy(id = "43", extRead = true, extReadSynced = true),
            ),
        )

        val pushes = mutableListOf<Pair<List<String>, Boolean>>()
        val api = object : FakeMinifluxApi() {
            override suspend fun markEntriesAsRead(entryIds: List<String>, read: Boolean) {
                pushes += entryIds to read
            }
        }

        Miniflux(api, db).pushPendingChanges()

        assertEquals(listOf(listOf("42") to true), pushes)
        assertTrue(db.entry.selectUnsyncedReadStates().isEmpty())
    }

    @Test
    fun pruneDeletedEntries_removesLocalEntriesMissingOnServer() = runBlocking {
        db.entry.insertOrReplace(
            listOf(entry().copy(id = "1"), entry().copy(id = "2"), entry().copy(id = "3")),
        )

        var scans = 0
        val api = object : FakeMinifluxApi() {
            override suspend fun getEntryIds(): Set<Long> {
                scans++
                return setOf(1L, 2L)
            }
        }

        assertTrue(Miniflux(api, db).pruneDeletedEntries())

        assertNotNull(db.entry.selectById("1"))
        assertNotNull(db.entry.selectById("2"))
        assertNull(db.entry.selectById("3"))
        // Two scans are unioned so a page shift cannot hide a live entry.
        assertEquals(2, scans)
    }

    @Test
    fun pruneDeletedEntries_unsupportedServerIsANoOp() = runBlocking {
        db.entry.insertOrReplace(listOf(entry().copy(id = "1")))

        val api = object : FakeMinifluxApi() {
            // Miniflux < 2.3.2 has no /v1/entries/ids endpoint.
            override suspend fun getEntryIds(): Set<Long>? = null
        }

        // The attempt still counts as done, so the caller records it and does
        // not retry on every sync.
        assertTrue(Miniflux(api, db).pruneDeletedEntries())
        assertNotNull(db.entry.selectById("1"))
    }

    @Test
    fun deleteFeedReportsFailureWithoutThrowing() = runBlocking {
        val api = object : FakeMinifluxApi() {
            override suspend fun deleteFeed(feedId: String) = throw java.io.IOException("boom")
        }

        val result = Miniflux(api, db).deleteFeed("1")

        assertTrue(result.isFailure)
    }

    @Test
    fun addFeedStoresNothingAndReturnsTheMappedFeed() = runBlocking {
        val api = object : FakeMinifluxApi() {
            override suspend fun addFeed(feedUrl: String, categoryId: Long?) = MinifluxFeed(
                id = 7,
                title = "New feed",
                feedUrl = feedUrl,
                siteUrl = "https://example.com/",
                categoryId = categoryId,
            )
        }

        val result = Miniflux(api, db).addFeed("https://example.com/feed.xml".toUrl(), null)

        assertEquals("7", result.feed.id)
        assertEquals("New feed", result.feed.title)
        assertEquals(
            listOf("https://example.com/feed.xml", "https://example.com/"),
            result.feedLinks.map { it.href },
        )
        assertTrue("addFeed does not persist; the caller does", db.feed.selectAll().isEmpty())
    }
}

/**
 * A fake `/v1/entries` change log that answers the way Miniflux does:
 * `changed_after` keeps the rows whose `changed_at` is after the cursor's whole
 * second, `offset` pages that window, and a page larger than
 * [MinifluxApi.MAX_PAGE_SIZE] is rejected (the real server answers HTTP 400).
 */
private class ChangedEntriesApi(private val entries: List<MinifluxEntry>) : FakeMinifluxApi() {

    override suspend fun getFeeds() = emptyList<MinifluxFeed>()

    override suspend fun getCategories() = emptyList<MinifluxCategory>()

    override suspend fun getEntriesChangedAfter(
        changedAfter: Instant,
        limit: Long,
        offset: Long,
    ): List<MinifluxEntry> {
        require(limit <= MinifluxApi.MAX_PAGE_SIZE) { "limit $limit exceeds the API ceiling" }
        // Miniflux compares against `time.Unix(epochSeconds, 0)`, so the whole
        // second is the resolution of the filter, not of the stored instants.
        val after = Instant.fromEpochSeconds(changedAfter.epochSeconds)
        return entries
            .filter { it.changedAt > after }
            .sortedBy { it.changedAt }
            .drop(offset.toInt())
            .take(limit.toInt())
    }
}

/** An entry DTO with everything the mapping needs, for backend-level tests. */
internal fun minifluxEntry(
    id: Long,
    status: MinifluxEntryStatus = MinifluxEntryStatus.UNREAD,
    publishedAt: Instant = Instant.parse("2024-01-01T00:00:00Z"),
    changedAt: Instant = publishedAt,
) = MinifluxEntry(
    id = id,
    feedId = 1,
    status = status,
    title = "entry $id",
    url = "",
    commentsUrl = "",
    publishedAt = publishedAt,
    changedAt = changedAt,
    content = "",
    author = "",
    starred = false,
    enclosures = emptyList(),
)
