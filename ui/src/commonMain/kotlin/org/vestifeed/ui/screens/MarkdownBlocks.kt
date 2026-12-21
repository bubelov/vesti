package org.vestifeed.ui.screens

/**
 * Splits the Markdown that the full-text fetch returns into [EntryBlock]s.
 *
 * The reader renders HTML and [parseEntryBlocks] is the only parser it has, so
 * the Markdown is first reduced to the small HTML subset that parser knows:
 * headings, paragraphs, anchors and pictures. Inline emphasis markers are
 * dropped rather than styled — this is the experimental full-text view, and the
 * reader's own typography, not the page's, is what should carry it.
 *
 * [title] is the entry's own title. DeepSeek starts the Markdown with the page's
 * `<h1>`, which would repeat the line the reader already prints above the body.
 */
internal fun parseMarkdownBlocks(
    markdown: String,
    baseUrl: String?,
    title: String?,
): List<EntryBlock> = parseEntryBlocks(markdownToHtml(markdown, title), baseUrl)

private fun markdownToHtml(markdown: String, title: String?): String {
    val html = StringBuilder()
    val paragraph = StringBuilder()
    var inFence = false

    fun flushParagraph() {
        if (paragraph.isEmpty()) return
        html.append("<p>").append(paragraph).append("</p>\n")
        paragraph.clear()
    }

    for (raw in markdown.lineSequence()) {
        val line = raw.trimEnd()
        val trimmed = line.trimStart()

        if (trimmed.startsWith("```")) {
            flushParagraph()
            html.append(if (inFence) "</pre>\n" else "<pre>")
            inFence = !inFence
            continue
        }
        if (inFence) {
            // Code is shown verbatim; escaping is what keeps it from being read
            // as markup by the HTML parser downstream.
            html.append(escapeHtml(line)).append('\n')
            continue
        }
        if (line.isBlank()) {
            flushParagraph()
            continue
        }

        val heading = HEADING.find(line)
        if (heading != null) {
            flushParagraph()
            val level = heading.groupValues[1].length
            val text = heading.groupValues[2].trim()
            if (level == 1 && text.equals(title?.trim(), ignoreCase = true)) continue
            html.append("<h").append(level).append('>')
                .append(inlineHtml(text))
                .append("</h").append(level).append(">\n")
            continue
        }

        val image = STANDALONE_IMAGE.find(line)
        if (image != null) {
            flushParagraph()
            html.append(figureHtml(image.groupValues[1], image.groupValues[2])).append('\n')
            continue
        }

        // `[id]: https://…` definitions only feed reference-style links, which
        // are not supported here; printing them would be noise.
        if (REFERENCE_DEFINITION.matches(line)) continue

        val bullet = BULLET.find(trimmed)
        if (bullet != null) {
            flushParagraph()
            paragraph.append("• ").append(inlineHtml(trimmed.substring(bullet.range.last + 1)))
            continue
        }
        val numbered = NUMBERED.find(trimmed)
        if (numbered != null) {
            // The marker is kept as written: the reader has no list styling, and
            // the number is what tells two items apart.
            flushParagraph()
            paragraph.append(inlineHtml(trimmed))
            continue
        }
        val quote = QUOTE.find(trimmed)
        if (quote != null) {
            flushParagraph()
            paragraph.append(inlineHtml(trimmed.substring(quote.range.last + 1)))
            continue
        }

        // A numbered item keeps its own marker; prose lines of the same
        // paragraph are joined, as Markdown source wraps them anywhere.
        if (paragraph.isNotEmpty()) paragraph.append(' ')
        paragraph.append(inlineHtml(trimmed))
    }
    flushParagraph()
    if (inFence) html.append("</pre>\n")
    return html.toString()
}

/** A `<figure>` for a Markdown image, with its alt text as the caption. */
private fun figureHtml(alt: String, src: String): String {
    val caption = alt.takeIf { it.isNotBlank() }?.let { "<figcaption>${escapeHtml(it)}</figcaption>" }
    return "<figure><img src=\"${src.replace("\"", "&quot;")}\">${caption.orEmpty()}</figure>"
}

/**
 * [text] as inline HTML: escaped first, then the Markdown constructs the reader
 * can render are turned into their HTML equivalent.
 *
 * URLs and code spans are stashed behind placeholders while emphasis markers
 * are stripped. Otherwise an underscore or asterisk in a URL
 * (`…/foo__bar__baz`) or a code span (`a*b*c`) would be matched by the
 * emphasis regexes and silently removed from it.
 */
private fun inlineHtml(text: String): String {
    var html = escapeHtml(text)
    // A picture inside a sentence has nowhere to go in this reader (it renders
    // only standalone pictures), and an anchor to the image file is noise.
    html = INLINE_IMAGE.replace(html, "")

    val links = mutableListOf<String>()
    html = INLINE_LINK.replace(html) { match ->
        // The href was escaped with the rest of the line; the parser hands it
        // back verbatim, so the reference has to become a plain ampersand again.
        val href = match.groupValues[2].replace("&amp;", "&")
        val token = placeholder(links.size)
        links += "<a href=\"$href\">${inlineFormatting(match.groupValues[1])}</a>"
        token
    }
    html = inlineFormatting(html)
    links.forEachIndexed { index, link ->
        html = html.replace(placeholder(index), link)
    }
    return html
}

/** Strips emphasis/code/strike markers while keeping code spans verbatim. */
private fun inlineFormatting(html: String): String {
    val codeSpans = mutableListOf<String>()
    var out = INLINE_CODE.replace(html) { match ->
        val token = placeholder(codeSpans.size)
        codeSpans += match.groupValues[1]
        token
    }
    out = STRONG.replace(out) { it.groupValues[1] }
    out = STRONG_UNDERSCORE.replace(out) { it.groupValues[1] }
    out = EMPHASIS.replace(out) { it.groupValues[1] }
    out = STRIKE.replace(out) { it.groupValues[1] }
    codeSpans.forEachIndexed { index, code ->
        out = out.replace(placeholder(index), code)
    }
    return out
}

/** A marker that no Markdown emphasis regex can match, using private-use chars. */
private fun placeholder(index: Int): String = "\uE000$index\uE001"

/** Escapes the characters that would otherwise be read as markup. */
private fun escapeHtml(text: String): String = text
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
    .replace("\"", "&quot;")

/** `## A heading`, with the optional closing hashes Markdown allows. */
private val HEADING = Regex("""^(#{1,6})\s+(.+?)\s*#*$""")

/** An image alone on its line, which is the only form rendered as a picture. */
private val STANDALONE_IMAGE = Regex("""^\s*!\[([^\]]*)\]\(\s*([^)\s]+)[^)]*\)\s*$""")

private val BULLET = Regex("""^[-*+]\s+""")

private val NUMBERED = Regex("""^\d{1,3}[.)]\s+""")

private val QUOTE = Regex("""^>\s*""")

private val REFERENCE_DEFINITION = Regex("""^\[[^\]]+]:\s*\S+""")

private val INLINE_LINK = Regex("""\[([^\]]*)\]\(\s*([^)\s]+)(?:\s+"[^"]*")?\s*\)""")

/** `![alt](src)` inside running text, as opposed to alone on its line. */
private val INLINE_IMAGE = Regex("""!\[[^\]]*\]\(\s*[^)\s]+[^)]*\)""")

private val INLINE_CODE = Regex("""`([^`]+)`""")

private val STRONG = Regex("""\*\*([^*]+)\*\*""")

private val STRONG_UNDERSCORE = Regex("""__([^_]+)__""")

private val EMPHASIS = Regex("""\*([^*]+)\*""")

private val STRIKE = Regex("""~~([^~]+)~~""")
