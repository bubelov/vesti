package org.vestifeed.ui.screens

import org.vestifeed.util.decodeHtmlEntities

/**
 * A renderable piece of an entry's HTML body, in document order. The reader
 * renders paragraphs as prose and images as actual pictures (with their
 * `<figcaption>` as a caption), instead of flattening everything to text.
 */
internal sealed interface EntryBlock {
    /** A block the reader renders as selectable, searchable prose. */
    sealed interface Prose : EntryBlock {
        /**
         * The block's plain text. For an HTML paragraph it may hold several
         * paragraphs separated by blank lines. [links] are the clickable spans
         * of [text] (half-open `[start, end)` ranges, in document order) with
         * the raw `href` their anchor declared.
         */
        val text: String
        val links: List<LinkSpan>
    }

    /** A run of body prose. */
    data class Paragraph(
        override val text: String,
        override val links: List<LinkSpan> = emptyList(),
    ) : Prose

    /**
     * A section heading, kept apart from the body so the reader can give it the
     * size and weight the article's own outline implies. [level] is the HTML
     * heading level, 1 being the top.
     */
    data class Heading(
        val level: Int,
        override val text: String,
        override val links: List<LinkSpan> = emptyList(),
    ) : Prose

    /** An `<img>` with a resolved, absolute URL and an optional caption. */
    data class Image(val url: String, val caption: String?) : EntryBlock
}

/**
 * A clickable span of an [EntryBlock.Paragraph]: the `[start, end)` range of its
 * `text` that opens [url]. [url] is the anchor's raw `href`; the reader resolves
 * it against the entry's own URL via [resolveLink].
 */
internal data class LinkSpan(val start: Int, val end: Int, val url: String)

/**
 * Splits [html] into [EntryBlock]s. `<figure>` blocks (and any stray `<img>`)
 * become image blocks, `<h1>`-`<h6>` become heading blocks; everything between
 * them is plain-prose stripped with [stripHtml]. Image sources are resolved against [baseUrl] (the entry's own
 * article URL) the same way paragraph links are, because feeds routinely write
 * them root-relative — a Hugo site publishes `<img src="/blog/img.webp">`. An
 * image that cannot be resolved to an absolute URL is dropped rather than
 * rendered broken.
 */
internal fun parseEntryBlocks(html: String, baseUrl: String? = null): List<EntryBlock> {
    if (html.isBlank()) return emptyList()

    val blocks = mutableListOf<EntryBlock>()
    var cursor = 0
    for (figure in FIGURE.findAll(html)) {
        addTextBlocks(html.substring(cursor, figure.range.first), baseUrl, blocks)

        val inner = figure.groupValues[1]
        val src = imageSrc(inner, baseUrl)
        val caption = FIGCAPTION.find(inner)
            ?.groupValues
            ?.get(1)
            ?.let { stripHtml(it) }
            ?.takeIf { it.isNotBlank() }
        if (src != null) blocks += EntryBlock.Image(src, caption)

        cursor = figure.range.last + 1
    }
    addTextBlocks(html.substring(cursor), baseUrl, blocks)
    return blocks
}

private fun addTextBlocks(
    chunk: String,
    baseUrl: String?,
    blocks: MutableList<EntryBlock>,
) {
    if (chunk.isBlank()) return

    var cursor = 0
    for (match in HEADING_OR_IMG.findAll(chunk)) {
        addParagraph(chunk.substring(cursor, match.range.first), blocks)
        val level = match.groups[1]?.value?.toIntOrNull()
        if (level != null) {
            val (text, links) = stripHtmlAndLinks(match.groups[2]!!.value)
            if (text.isNotBlank()) blocks += EntryBlock.Heading(level, text, links)
        } else {
            val src = imageSrc(match.value, baseUrl)
            if (src != null) blocks += EntryBlock.Image(src, caption = null)
        }
        cursor = match.range.last + 1
    }
    addParagraph(chunk.substring(cursor), blocks)
}

private fun addParagraph(html: String, blocks: MutableList<EntryBlock>) {
    if (html.isBlank()) return
    val (text, links) = stripHtmlAndLinks(html)
    if (text.isNotBlank()) blocks += EntryBlock.Paragraph(text, links)
}

/**
 * [stripHtml]s [html] (paragraph-preserving) while recording where each
 * `<a href=…>`'s text landed in the result, so the reader can make it
 * clickable. Anchors without an `href` are left as plain prose.
 *
 * The text is stripped from the document as a whole, so its whitespace is
 * collapsed exactly once; each anchor's own text is then located inside it, in
 * document order and after the previous link. The stripped length of the
 * prefix biases the search past an identical literal sitting earlier in the
 * paragraph, while the previous link's end keeps the spans from overlapping.
 */
private fun stripHtmlAndLinks(html: String): Pair<String, List<LinkSpan>> {
    val text = stripHtml(html, preserveParagraphs = true)
    val links = mutableListOf<LinkSpan>()
    var cursor = 0
    for (match in ANCHOR.findAll(html)) {
        val href = HREF.find(match.groupValues[1])?.groupValues?.get(1)
            ?.trim()
            ?.decodeHtmlEntities()
            .orEmpty()
        if (href.isEmpty()) continue
        val anchorText = stripHtml(match.groupValues[2], preserveParagraphs = true).trim()
        if (anchorText.isEmpty()) continue

        val prefixLength = stripHtml(
            html.substring(0, match.range.first),
            preserveParagraphs = true,
        ).length
        val from = maxOf(cursor, prefixLength - 1).coerceIn(0, text.length)
        val start = text.indexOf(anchorText, from).takeIf { it >= 0 }
            ?: text.indexOf(anchorText, cursor).takeIf { it >= 0 }
            ?: continue

        links += LinkSpan(start, start + anchorText.length, href)
        cursor = start + anchorText.length
    }
    return text to links
}

/**
 * The URL a paragraph link should open, or null when [href] is not something
 * worth opening. Absolute `http(s)`, protocol-relative and `mailto:`/`tel:`
 * targets pass through; a relative target is resolved against [baseUrl] (the
 * entry's own article URL); a bare fragment or `javascript:` is dropped.
 */
internal fun resolveLink(href: String, baseUrl: String?): String? {
    val target = href.trim()
    if (target.isEmpty()) return null
    val lower = target.lowercase()
    return when {
        lower.startsWith("http://") || lower.startsWith("https://") -> target
        target.startsWith("//") -> "https:$target"
        lower.startsWith("mailto:") || lower.startsWith("tel:") -> target
        lower.startsWith("javascript:") || target.startsWith("#") -> null
        target.startsWith("/") -> originOf(baseUrl)?.let { it + target }
        target.startsWith("?") -> baseWithoutQueryAndFragment(baseUrl)?.let { it + target }
        else -> directoryOf(baseUrl)?.let { it + target }
    }
}

/** `scheme://host[:port]` of [url], or null when it has no scheme. */
private fun originOf(url: String?): String? {
    if (url.isNullOrBlank()) return null
    val cleaned = url.substringBefore('#').substringBefore('?')
    val schemeEnd = cleaned.indexOf("://")
    if (schemeEnd < 0) return null
    val hostStart = schemeEnd + 3
    val pathStart = cleaned.indexOf('/', startIndex = hostStart)
    return if (pathStart < 0) cleaned else cleaned.substring(0, pathStart)
}

/** [url] without its fragment or query, or null when it has no scheme. */
private fun baseWithoutQueryAndFragment(url: String?): String? {
    if (url.isNullOrBlank()) return null
    val cleaned = url.substringBefore('#').substringBefore('?')
    val schemeEnd = cleaned.indexOf("://")
    if (schemeEnd <= 0) return null
    return cleaned
}

/** The directory of [url] (everything up to and including its last slash). */
private fun directoryOf(url: String?): String? {
    if (url.isNullOrBlank()) return null
    val withoutQuery = url.substringBefore('#').substringBefore('?')
    val slash = withoutQuery.lastIndexOf('/')
    val schemeEnd = withoutQuery.indexOf("://")
    return if (slash <= schemeEnd + 2) {
        originOf(withoutQuery)?.plus("/")
    } else {
        withoutQuery.substring(0, slash + 1)
    }
}

/**
 * The absolute URL of the first `<img src=…>` in [html], or null. A relative
 * source is resolved against [baseUrl]; anything that does not end up as an
 * absolute `http(s)` URL is dropped.
 */
private fun imageSrc(html: String, baseUrl: String?): String? {
    val src = IMG_SRC.find(html)?.groupValues?.get(1)?.trim()?.decodeHtmlEntities().orEmpty()
    if (src.isEmpty()) return null
    val resolved = resolveLink(src, baseUrl) ?: return null
    return resolved.takeIf {
        it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
    }
}

/**
 * A heading or a stray image, in document order. Group 1 is the heading level
 * and group 2 its inner markup; both are absent for an `<img>`.
 */
private val HEADING_OR_IMG = Regex(
    "<h([1-6])\\b[^>]*>(.*?)</h\\1\\s*>|<img\\b[^>]*>",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

private val IMG_SRC = Regex(
    """\bsrc\s*=\s*["']([^"']+)["']""",
    RegexOption.IGNORE_CASE,
)

/** An `<a>` anchor: group 1 is its attributes, group 2 its inner markup. */
private val ANCHOR = Regex(
    "<a\\b([^>]*)>(.*?)</a\\s*>",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

/** The `href` of an anchor's attributes. */
private val HREF = Regex(
    """\bhref\s*=\s*["']([^"']*)["']""",
    RegexOption.IGNORE_CASE,
)

private val FIGURE = Regex(
    "<figure\\b[^>]*>(.*?)</figure>",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

private val FIGCAPTION = Regex(
    "<figcaption\\b[^>]*>(.*?)</figcaption>",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)
