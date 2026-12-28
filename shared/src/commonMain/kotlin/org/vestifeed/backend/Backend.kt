package org.vestifeed.backend

import io.ktor.http.Url
import org.vestifeed.db.Database
import org.vestifeed.db.table.ConfTable
import org.vestifeed.db.table.EntryTable
import org.vestifeed.db.table.FeedTable
import org.vestifeed.db.table.LinkTable
import org.vestifeed.util.toUrl
import org.vestifeed.util.withHttpsScheme

abstract class Backend(protected val db: Database) {
    data class AddFeedResult(
        val feed: FeedTable.Feed,
        val feedLinks: List<LinkTable.Link>,
        val entries: List<Pair<EntryTable.Entry, List<LinkTable.Link>>>,
    )

    abstract suspend fun addFeed(url: Url, categoryId: Long?): AddFeedResult

    abstract suspend fun getFeeds(): List<FeedTable.Feed>

    abstract suspend fun updateFeedTitle(
        feedId: String,
        newTitle: String,
    ): Result<Unit>

    abstract suspend fun deleteFeed(feedId: String): Result<Unit>

    abstract suspend fun sync(initial: Boolean)

    /**
     * Pushes the local read/bookmark changes that have not reached the server
     * yet, without pulling anything back. This is the cheap path a single entry
     * action uses; backends that keep their state locally (Embedded) make it a
     * no-op.
     */
    open suspend fun pushPendingChanges() {}

    /**
     * Removes local entries that no longer exist on the server. Returns true
     * when the backend owns the entry catalog and the attempt was applicable
     * (even if the server is too old to expose the ID list), so the caller can
     * record the attempt and not retry on every sync. Backends that keep their
     * state locally return false.
     */
    open suspend fun pruneDeletedEntries(): Boolean = false
}

suspend fun backend(db: Database, userAgent: String = ""): Backend {
    val conf = db.conf.select()
    return when (conf.backend) {
        ConfTable.Backend.Miniflux -> {
            if (conf.minifluxUrl.isNullOrBlank() || conf.minifluxToken.isNullOrBlank()) {
                Embedded(db, userAgent)
            } else {
                Miniflux(
                    api = MinifluxHttpApi(
                        client = minifluxHttpClient(token = conf.minifluxToken, userAgent = userAgent),
                        // The API root; every endpoint path below it.
                        baseUrl = minifluxApiBaseUrl(conf.minifluxUrl),
                    ),
                    db = db,
                )
            }
        }

        ConfTable.Backend.Embedded -> Embedded(db, userAgent)
        null -> Embedded(db, userAgent)
    }
}

private fun minifluxApiBaseUrl(serverUrl: String): Url =
    "${serverUrl.trim().trimEnd('/').withHttpsScheme()}/v1/".toUrl()

/**
 * Checks a Miniflux server URL and token without persisting them.
 *
 * Uses `GET /v1/me` rather than a feed request: it verifies the server and
 * token without downloading data the first sync is about to fetch anyway.
 * Sign-in must not write credentials to [ConfTable] before the server accepts
 * them: a rejected attempt would otherwise become the stored session, and the
 * next launch would boot into the main UI with syncs that can only fail. The
 * temporary client is closed here so a failed attempt does not leak it.
 */
suspend fun validateMinifluxCredentials(
    minifluxUrl: String,
    minifluxToken: String,
    userAgent: String = "",
) {
    val client = minifluxHttpClient(token = minifluxToken, userAgent = userAgent)
    try {
        MinifluxHttpApi(client, minifluxApiBaseUrl(minifluxUrl)).validateCredentials()
    } finally {
        client.close()
    }
}
