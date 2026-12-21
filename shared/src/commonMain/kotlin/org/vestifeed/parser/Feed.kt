package org.vestifeed.parser

import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.parser.Parser

sealed class Feed

fun feed(bytes: ByteArray, mediaType: String): FeedResult {
    val normalizedType = mediaType.trim().lowercase()
    return if (
        normalizedType.startsWith("application/rss+xml")
        || normalizedType.startsWith("application/x-rss+xml")
        || normalizedType.startsWith("application/atom+xml")
        || normalizedType.startsWith("application/x-atom+xml")
        || normalizedType.startsWith("application/rdf+xml")
        || normalizedType.startsWith("application/x-rdf+xml")
        || normalizedType.startsWith("application/xml")
        || normalizedType.startsWith("text/xml")
        // Some servers (notably Google Sites / Blogger) label Atom/RSS feeds as
        // text/plain. Probe the body as XML and let the parser figure out the
        // format — XML parsing will fail loudly if the body really isn't XML.
        || normalizedType.startsWith("text/plain")
    ) {
        feedFromXml(bytes)
    } else {
        FeedResult.UnsupportedMediaType(mediaType)
    }
}

private fun feedFromXml(bytes: ByteArray): FeedResult = runCatching {
    val document = Ksoup.parse(bytes.decodeToString(), Parser.xmlParser())
    if (document.children().isEmpty()) {
        throw IllegalStateException("Failed to parse feed")
    }
    documentToFeedResult(document)
}.getOrElse { FeedResult.ParserError(it) }

private fun documentToFeedResult(document: Document): FeedResult {
    return when (feedType(document)) {
        FeedType.ATOM -> {
            atomFeed(document).map {
                FeedResult.Success(it)
            }.getOrElse {
                FeedResult.ParserError(it)
            }
        }

        FeedType.RSS -> {
            rssFeed(document).map {
                FeedResult.Success(it)
            }.getOrElse {
                FeedResult.ParserError(it)
            }
        }

        FeedType.RDF -> {
            rdfFeed(document).map {
                FeedResult.Success(it)
            }.getOrElse {
                FeedResult.ParserError(it)
            }
        }

        FeedType.UNKNOWN -> FeedResult.UnsupportedFeedType
    }
}
