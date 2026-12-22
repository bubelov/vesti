package org.vestifeed.ui.screens

import org.vestifeed.util.decodeHtmlEntities

/**
 * Turns an HTML fragment into plain text. Non-prose content (script/style
 * bodies and comments) is dropped, tags are replaced with a space so adjacent
 * blocks do not run together, HTML character references are decoded, and runs
 * of whitespace are collapsed. This is deliberately a very small helper: the
 * Compose screens only need readable prose, not a full HTML parser or renderer.
 *
 * When [preserveParagraphs] is set, block-level boundaries (`</p>`, `</div>`,
 * headings, list items, `<br>`, …) become newlines instead of spaces, so the
 * article's paragraphing survives for the entry detail view. The default
 * (summaries, search results) still flattens to a single line.
 */
internal fun stripHtml(html: String, preserveParagraphs: Boolean = false): String {
    // Drop script/style bodies and comments before tags so their contents never
    // reach the prose.
    val prose = html
        .replace(SCRIPT_OR_STYLE, " ")
        .replace(COMMENT, " ")

    var text = if (preserveParagraphs) {
        // Collapse the source's own formatting whitespace first, then turn
        // block boundaries into newlines so only real paragraph breaks remain.
        // Remaining inline tags vanish without introducing a space between
        // adjacent words.
        prose
            .replace(WHITESPACE, " ")
            .replace(BR, "\n")
            .replace(LINE_END, "\n")
            .replace(CELL_END, " ")
            .replace(PARAGRAPH_END, "\n\n")
            .replace(PARAGRAPH_START, "\n\n")
            .replace(TAG, "")
    } else {
        // Block-level tags separate runs of text; inline tags (<em>, <b>,
        // <a>, …) must not split a word into pieces.
        prose.replace(BLOCK_TAG, " ").replace(TAG, "")
    }

    // Decode references, then fold non-breaking spaces into ordinary ones so
    // whitespace collapsing and matching see a single kind of space.
    text = text.decodeHtmlEntities().replace('\u00A0', ' ')

    // Some feeds double-encode their HTML body, so block markup appears only
    // after entity decoding. Strip that markup too, but leave an escaped
    // inline tag such as `&lt;b&gt;` in ordinary prose alone: it is literal
    // article text, not a tag the source meant to render.
    if (containsBlockMarkup(text)) {
        val decoded = text
            .replace(SCRIPT_OR_STYLE, " ")
            .replace(COMMENT, " ")
        text = if (preserveParagraphs) {
            decoded
                .replace(BR, "\n")
                .replace(LINE_END, "\n")
                .replace(CELL_END, " ")
                .replace(PARAGRAPH_END, "\n\n")
                .replace(PARAGRAPH_START, "\n\n")
                .replace(TAG, "")
        } else {
            decoded.replace(BLOCK_TAG, " ").replace(TAG, "")
        }
    }

    return if (preserveParagraphs) {
        text
            .replace(HORIZONTAL_WHITESPACE, " ")
            .replace(SPACES_AROUND_NEWLINE, "\n")
            .replace(BLANK_LINES, "\n\n")
            .trim()
    } else {
        text.replace(WHITESPACE, " ").trim()
    }
}

private fun containsBlockMarkup(text: String): Boolean =
    PARAGRAPH_START.containsMatchIn(text) ||
        PARAGRAPH_END.containsMatchIn(text) ||
        BR.containsMatchIn(text) ||
        LINE_END.containsMatchIn(text) ||
        CELL_END.containsMatchIn(text) ||
        SCRIPT_OR_STYLE.containsMatchIn(text) ||
        COMMENT.containsMatchIn(text)

private val TAG = Regex("""</?[A-Za-z](?:[^>"']|"[^"]*"|'[^']*')*>|<![^>]*>""")
private val BLOCK_TAG = Regex(
    """</?(?:p|div|section|article|header|footer|aside|nav|main|blockquote|pre|figure|figcaption|h[1-6]|ul|ol|li|table|tr|td|th|dl|dt|dd|br)\b(?:[^>"']|"[^"]*"|'[^']*')*>""",
    RegexOption.IGNORE_CASE,
)
private val WHITESPACE = Regex("\\s+")
private val HORIZONTAL_WHITESPACE = Regex("[\\t\\x0B\\f\\r ]+")
private val SPACES_AROUND_NEWLINE = Regex(" *\\n *")
private val BLANK_LINES = Regex("\\n{3,}")

/** A `<script>` or `<style>` block, including its body. */
private val SCRIPT_OR_STYLE = Regex(
    "<(script|style)\\b[^>]*>.*?</\\1\\s*>",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

/** An HTML comment. */
private val COMMENT = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)

/** A hard line break. */
private val BR = Regex("""<br\b(?:[^>"']|"[^"]*"|'[^']*')*/?>""", RegexOption.IGNORE_CASE)

/**
 * Ends of line-oriented blocks: list items and table rows read as separate
 * lines, not separate paragraphs.
 */
private val LINE_END = Regex("</(?:li|tr|dt|dd)\\s*>", RegexOption.IGNORE_CASE)

/** Table cells stay on one line, separated by a space. */
private val CELL_END = Regex("</(?:td|th)\\s*>", RegexOption.IGNORE_CASE)

/** Starts of paragraph-level blocks; text before them is separated as well. */
private val PARAGRAPH_START = Regex(
    """<(?:p|div|section|article|header|footer|aside|nav|main|blockquote|pre|figure|figcaption|h[1-6]|ul|ol|table|dl)\b(?:[^>"']|"[^"]*"|'[^']*')*>""",
    RegexOption.IGNORE_CASE,
)

/** Ends of paragraph-level blocks; these get a blank line before the next one. */
private val PARAGRAPH_END = Regex(
    "</(?:p|div|section|article|header|footer|aside|nav|main|blockquote|pre|figure|figcaption|h[1-6]|ul|ol|table|dl)\\s*>",
    RegexOption.IGNORE_CASE,
)
