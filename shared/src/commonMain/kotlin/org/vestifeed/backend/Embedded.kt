package org.vestifeed.backend

import com.fleeksoft.ksoup.Ksoup
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import org.vestifeed.db.Database
import org.vestifeed.db.table.FeedTable
import org.vestifeed.http.vestiFetchHttpClient
import org.vestifeed.parser.FeedResult
import org.vestifeed.parser.feed
import org.vestifeed.platform.proxiedUrl
import org.vestifeed.util.resolveHttpUrl
import org.vestifeed.util.toUrl

open class Embedded(
    db: Database,
    userAgent: String = "",
    httpClient: HttpClient = vestiFetchHttpClient(userAgent),
) : Backend(db) {

    private val httpClient = httpClient

    private val fetcher = EmbeddedFeedFetcher(db, httpClient)

    override suspend fun addFeed(url: Url, categoryId: Long?): AddFeedResult {
        val response = httpClient.get(proxiedUrl(url.toString()))

        if (!response.status.isSuccess()) {
            throw Exception("Cannot fetch feed (url = $url, code = ${response.status.value})")
        }

        val contentType = response.contentType()?.toString() ?: ""

        if (contentType.lowercase().startsWith("text/html")) {
            val html = try {
                Ksoup.parse(response.bodyAsText())
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                throw Exception("Failed to read response", t)
            }

            val feedElements = buildList {
                addAll(html.select("link[type=\"application/atom+xml\"]"))
                addAll(html.select("link[type=\"application/rss+xml\"]"))
            }.filter { it.attr("href").isNotBlank() }

            if (feedElements.isEmpty()) {
                throw Exception("Cannot find feed links in HTML page (url = $url)")
            }

            val feedUrl = feedElements.firstNotNullOfOrNull { element ->
                resolveHttpUrl(url.toString(), element.attr("href"))?.toUrl()
            } ?: throw Exception("Invalid feed link in HTML page (url = $url)")
            return addFeed(feedUrl, categoryId)
        } else {
            val result = try {
                feed(response.readRawBytes(), contentType)
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                throw Exception("Failed to read response", t)
            }

            return when (result) {
                is FeedResult.Success -> {
                    val (feed, feedLinks) = result.feed.toFeed(url)
                    AddFeedResult(
                        feed = feed,
                        feedLinks = feedLinks,
                        entries = resolveEntryIds(db, feed.id, result.feed.getEntries(feed.id)),
                    )
                }

                is FeedResult.UnsupportedMediaType -> {
                    throw Exception("Unsupported media type: ${result.mediaType}")
                }

                is FeedResult.UnsupportedFeedType -> {
                    throw Exception("Unsupported feed type")
                }

                is FeedResult.IOError -> {
                    throw result.cause
                }

                is FeedResult.ParserError -> {
                    throw result.cause
                }
            }
        }
    }

    override suspend fun getFeeds(): List<FeedTable.Feed> {
        return db.feed.selectAll()
    }

    override suspend fun updateFeedTitle(feedId: String, newTitle: String): Result<Unit> {
        return Result.success(Unit)
    }

    override suspend fun deleteFeed(feedId: String): Result<Unit> {
        return Result.success(Unit)
    }

    override suspend fun sync(initial: Boolean) {
        val feeds = db.feed.selectAll()

        for (feed in feeds) {
            // One broken feed must not stop every later feed in the list from
            // syncing; skip it and continue with the rest.
            val feedEntries = try {
                fetcher.fetchEntries(feed)
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                println("vesti: could not sync embedded feed ${feed.id}: $t")
                continue
            }
            db.transaction {
                // The feed document never carries read/bookmark state; keep
                // whatever the reader set locally instead of resetting it to
                // the fresh entry's defaults.
                val localStates = db.entry.selectLocalStatesByFeedId(feed.id)
                val entries = feedEntries.map { (entry, _) ->
                    val local = localStates[entry.id]
                    if (local == null) {
                        entry
                    } else {
                        entry.copy(
                            extRead = local.extRead,
                            extReadSynced = local.extReadSynced,
                            extBookmarked = local.extBookmarked,
                            extBookmarkedSynced = local.extBookmarkedSynced,
                        )
                    }
                }
                db.entry.insertOrReplace(entries)
                for (feedEntry in feedEntries) {
                    db.link.reconcileForEntry(feedEntry.first.id, feedEntry.second)
                }
            }
        }
        // State is local in Embedded mode, so any pending flags left by entry
        // actions are already satisfied and must not linger forever.
        pushPendingChanges()
    }

    /**
     * Every entry's state is local in Embedded mode, so there is no server to
     * push to; clear the pending flags the entry actions set. Otherwise they
     * would stay pending forever and, if the reader later switches to a
     * Miniflux session, the server push would try to send these URL-keyed
     * entries as numeric Miniflux IDs.
     */
    override suspend fun pushPendingChanges() {
        val reads = db.entry.selectUnsyncedReadStates()
        val bookmarks = db.entry.selectUnsyncedBookmarkStates()
        if (reads.isEmpty() && bookmarks.isEmpty()) return
        db.transaction {
            reads.forEach { db.entry.markReadSyncedIfUnchanged(it.id, it.value) }
            bookmarks.forEach { db.entry.markBookmarkedSyncedIfUnchanged(it.id, it.value) }
        }
    }

    /**
     * Embedded feeds are a sliding window: an item missing from the latest
     * document may simply have rolled out of the feed, not been deleted. The
     * local archive is intentional, so there is nothing safe to prune here;
     * [resolveEntryIds] prevents the duplicates that used to grow it.
     */
    override suspend fun pruneDeletedEntries(): Boolean = false
}
