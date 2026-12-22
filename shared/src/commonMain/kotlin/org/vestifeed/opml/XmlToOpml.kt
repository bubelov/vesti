package org.vestifeed.opml

import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.parser.Parser

fun String.toOpml(): OpmlDocument {
    val xmlDocument = Ksoup.parse(this, Parser.xmlParser())
    return xmlDocument.toOpml()
}

private fun Document.toOpml(): OpmlDocument {
    val opmlElement = children().firstOrNull()
        ?: throw Exception("OPML document is empty")

    if (!opmlElement.tagName().equals("opml", ignoreCase = true)) {
        throw Exception("Document is not an OPML document")
    }

    if (!opmlElement.hasAttr("version")) {
        throw Exception("OPML version is missing")
    }

    val opmlVersion = opmlVersion(opmlElement.attr("version").trim()).getOrElse {
        throw Exception("Unsupported OPML version: ${opmlElement.attr("version")}", it)
    }

    val bodyElements = opmlElement.getElementsByTag("body")

    if (bodyElements.size == 0) {
        throw Exception("Document has no body")
    }

    if (bodyElements.size > 1) {
        throw Exception("Only a single body tag is permitted")
    }

    val bodyElement = bodyElements.first()!!

    val topLevelOutlines = bodyElement
        .children()
        .map { it.toOutline() }

    return OpmlDocument(
        version = opmlVersion,
        outlines = topLevelOutlines,
    )
}

private fun Element.toOutline(): OpmlOutline {
    return OpmlOutline(
        text = attr("text"),
        outlines = children().map { it.toOutline() },
        xmlUrl = attr("xmlUrl"),
        htmlUrl = attr("htmlUrl"),
        extOpenEntriesInBrowser = when (attr("news:openEntriesInBrowser").trim().lowercase()) {
            "true" -> true
            "false" -> false
            "null" -> null
            // Older OPML files omitted the attribute; its historical default
            // is "open in the app", i.e. false.
            else -> false
        },
        extShowPreviewImages = when (attr("news:showPreviewImages").trim().lowercase()) {
            "true" -> true
            "false" -> false
            else -> null
        },
    )
}
