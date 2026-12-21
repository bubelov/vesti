package org.vestifeed.backend

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlin.time.Clock
import okio.ByteString.Companion.encodeUtf8
import org.vestifeed.db.Database
import org.vestifeed.db.table.EntryTable
import org.vestifeed.db.table.FeedTable
import org.vestifeed.db.table.LinkTable
import org.vestifeed.parser.AtomEntry
import org.vestifeed.parser.AtomEntryContentType
import org.vestifeed.parser.AtomFeed
import org.vestifeed.parser.AtomLink
import org.vestifeed.parser.AtomLinkRel
import org.vestifeed.parser.Feed
import org.vestifeed.parser.FeedResult
import org.vestifeed.parser.RssFeed
import org.vestifeed.parser.RssItem
import org.vestifeed.parser.RssItemGuid
import org.vestifeed.parser.feed
import org.vestifeed.platform.proxiedUrl
import org.vestifeed.util.toInstant
import org.vestifeed.util.toInstantOrNull
import org.vestifeed.util.toUrlOrNull

typealias ParsedFeed = Feed

internal class EmbeddedFeedFetcher(
    private val db: Database,
    private val httpClient: HttpClient,
) {

    suspend fun fetchEntries(
        feed: FeedTable.Feed,
    ): List<Pair<EntryTable.Entry, List<LinkTable.Link>>> {
        val feedLinks = db.link.selectByFeedId(feed.id)
        val feedSelfLink = feedLinks.firstOrNull { it.rel is AtomLinkRel.Self }
            ?: throw Exception("self link is missing")
        val response = httpClient.get(proxiedUrl(feedSelfLink.href))
        if (!response.status.isSuccess()) throw Exception("feed request failed")
        val feedResult = feed(response.readRawBytes(), response.contentType()?.toString() ?: "")
        return when (feedResult) {
            is FeedResult.Success ->
                resolveEntryIds(db, feed.id, feedResult.feed.getEntries(feed.id))

            is FeedResult.UnsupportedMediaType -> throw Exception("unsupported media type")
            is FeedResult.UnsupportedFeedType -> throw Exception("unsupported feed type")
            is FeedResult.IOError -> throw feedResult.cause
            is FeedResult.ParserError -> throw feedResult.cause
        }
    }
}

internal fun ParsedFeed.toFeed(feedUrl: Url): Pair<FeedTable.Feed, List<LinkTable.Link>> {
    return when (this) {
        is AtomFeed -> {
            // RFC 4287 does not require a rel="self" link. Fall back to the URL
            // we fetched so the feed still has an identity and something to
            // sync against, instead of throwing on add.
            val documentSelf = links
                .asSequence()
                .filter { it.rel == AtomLinkRel.Self }
                .map { it.href }
                .firstOrNull { it.isNotBlank() && it.toUrlOrNull() != null }

            val feedId = documentSelf ?: feedUrl.toString()
            val parsedLinks = links.map { it.toLink(feedId = feedId, entryId = null) }
            val selfLink = parsedLinks.firstOrNull {
                it.rel is AtomLinkRel.Self && it.href == feedId
            } ?: LinkTable.Link(
                id = null,
                feedId = feedId,
                entryId = null,
                href = feedUrl.toString(),
                rel = AtomLinkRel.Self,
                type = null,
                hreflang = null,
                title = null,
                length = null,
                extEnclosureDownloadProgress = null,
                extCacheUri = null,
            )
            val otherLinks = parsedLinks.filterNot { it.rel is AtomLinkRel.Self }

            Pair(
                FeedTable.Feed(
                    id = feedId,
                    title = title,
                    extOpenEntriesInBrowser = false,
                    extShowPreviewImages = null,
                ), listOf(selfLink) + otherLinks
            )
        }

        is RssFeed -> {
            // The feed URL, not the site's <link>, is the identity: several
            // feeds of one site (for example the main feed and a comments
            // feed) all share the same site link, and keying on it would make
            // them overwrite each other.
            val feedId = feedUrl.toString()

            val selfLink = LinkTable.Link(
                feedId = feedId,
                entryId = null,
                href = feedId,
                rel = AtomLinkRel.Self,
                type = null,
                hreflang = null,
                title = null,
                length = null,
                extEnclosureDownloadProgress = null,
                extCacheUri = null,
                id = null,
            )

            val alternateLink = LinkTable.Link(
                feedId = feedId,
                entryId = null,
                href = channel.link,
                rel = AtomLinkRel.Alternate,
                type = null,
                hreflang = null,
                title = null,
                length = null,
                extEnclosureDownloadProgress = null,
                extCacheUri = null,
                id = null,
            )

            Pair(
                FeedTable.Feed(
                    id = feedId,
                    title = channel.title,
                    extOpenEntriesInBrowser = false,
                    extShowPreviewImages = null,
                ), listOf(selfLink, alternateLink)
            )
        }
    }
}

internal fun ParsedFeed.getEntries(feedId: String): List<Pair<EntryTable.Entry, List<LinkTable.Link>>> {
    return when (this) {
        is RssFeed -> {
            this.channel.items
                .getOrElse { emptyList() }
                .filter { it.isSuccess }
                .map { it.getOrThrow().toEntry(feedId) }
        }

        is AtomFeed -> {
            this.entries.map { it.toEntry(feedId) }
        }
    }
}

/**
 * Keeps the id of an entry that already exists under the same article URL.
 *
 * RSS items without a guid are keyed by a `feed-id:` hash of their content, so
 * editing the description changes the id and used to insert a second copy of
 * the same article. The link is the stable identity; this runs before the rows
 * are written and rewrites both the entry id and its links when an older row
 * is found.
 *
 * Only the content-hash ids are resolved: a guid (or an Atom id) is already a
 * stable identity, and two distinct items may legitimately share one URL.
 */
internal suspend fun resolveEntryIds(
    db: Database,
    feedId: String,
    entries: List<Pair<EntryTable.Entry, List<LinkTable.Link>>>,
): List<Pair<EntryTable.Entry, List<LinkTable.Link>>> {
    val existingByHref = db.link.selectAlternateEntryIdsByFeedId(feedId)

    return entries.map { (entry, links) ->
        if (!entry.id.startsWith("feed-id:")) return@map entry to links

        val alternateHref = links.firstOrNull { it.rel is AtomLinkRel.Alternate }?.href
        val existingId = alternateHref?.let(existingByHref::get)
        if (existingId == null || existingId == entry.id) {
            entry to links
        } else {
            entry.copy(id = existingId) to links.map { it.copy(entryId = existingId) }
        }
    }
}

internal fun AtomLink.toLink(
    feedId: String?,
    entryId: String?,
): LinkTable.Link {
    return LinkTable.Link(
        id = null,
        feedId = feedId,
        entryId = entryId,
        href = href,
        rel = rel,
        type = type,
        hreflang = hreflang,
        title = title,
        length = length,
        extEnclosureDownloadProgress = null,
        extCacheUri = null,
    )
}

internal fun AtomEntry.toEntry(feedId: String): Pair<EntryTable.Entry, List<LinkTable.Link>> {
    val now = Clock.System.now()
    val publishedAt = published.toInstantOrNull()
    val updatedAt = updated.toInstantOrNull()
    return Pair(
        EntryTable.Entry(
            contentType = content.type.asContentType(),
            contentSrc = content.src,
            contentText = content.text,
            summary = summary?.text ?: "",
            id = id,
            feedId = feedId,
            title = title,
            published = publishedAt ?: updatedAt ?: now,
            updated = updatedAt ?: publishedAt ?: now,
            authorName = authorName,
            extRead = false,
            extReadSynced = true,
            extBookmarked = false,
            extBookmarkedSynced = true,
            extCommentsUrl = "",
            extOpenGraphImageChecked = false,
            extOpenGraphImageUrl = "",
            extOpenGraphImageFetchedAt = null,
            extOpenGraphImageLog = "[]",
        ), links.map {
            LinkTable.Link(
                id = null,
                feedId = null,
                entryId = id,
                href = it.href,
                rel = it.rel,
                type = it.type,
                hreflang = it.hreflang,
                title = it.title,
                length = it.length,
                extEnclosureDownloadProgress = null,
                extCacheUri = null,
            )
        }
    )
}

internal fun RssItem.toEntry(feedId: String): Pair<EntryTable.Entry, List<LinkTable.Link>> {
    val id = when (val guid = guid) {
        is RssItemGuid.StringGuid -> "guid:${guid.value}"
        is RssItemGuid.UrlGuid -> "guid:${guid.value}"
        else -> {
            val feedIdComponent = "feed-id:$feedId"
            val titleHashComponent = "title-sha256:${sha256(title ?: "")}"
            val descriptionHashComponent = "description-sha256:${sha256(description ?: "")}"
            "$feedIdComponent,$titleHashComponent,$descriptionHashComponent"
        }
    }

    val links = mutableListOf<LinkTable.Link>()

    if (!link.isNullOrBlank()) {
        links += LinkTable.Link(
            id = null,
            feedId = null,
            entryId = id,
            href = link,
            rel = AtomLinkRel.Alternate,
            type = "text/html",
            hreflang = "",
            title = "",
            length = null,
            extEnclosureDownloadProgress = null,
            extCacheUri = null,
        )
    }

    if (enclosure != null) {
        links += LinkTable.Link(
            id = null,
            feedId = null,
            entryId = id,
            href = enclosure.url,
            rel = AtomLinkRel.Enclosure,
            type = enclosure.type,
            hreflang = "",
            title = "",
            length = enclosure.length,
            extEnclosureDownloadProgress = null,
            extCacheUri = null,
        )
    }

    val rawDescription = description ?: ""
    val summary = rawDescription.toEntrySummary()
    val published = pubDate ?: Clock.System.now()

    return Pair(
        EntryTable.Entry(
            contentType = "html",
            contentSrc = "",
            contentText = rawDescription,
            summary = summary,
            id = id,
            feedId = feedId,
            title = title ?: "",
            published = published,
            updated = published,
            authorName = author ?: "",
            extRead = false,
            extReadSynced = true,
            extBookmarked = false,
            extBookmarkedSynced = true,
            extCommentsUrl = "",
            extOpenGraphImageChecked = false,
            extOpenGraphImageUrl = "",
            extOpenGraphImageFetchedAt = null,
            extOpenGraphImageLog = "[]",
        ), links
    )
}

private fun AtomEntryContentType.asContentType(): String = when (this) {
    AtomEntryContentType.Text -> "text"
    AtomEntryContentType.Html -> "html"
    AtomEntryContentType.Xhtml -> "xhtml"
    is AtomEntryContentType.Mime -> mime
}

private fun sha256(string: String): String {
    return string.encodeUtf8().sha256().base64()
}
