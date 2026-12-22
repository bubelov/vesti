package org.vestifeed.backend

import org.vestifeed.util.decodeHtmlEntities

/**
 * Build the one-line summary shown in the entries list from a raw HTML
 * description.
 *
 * RSS posts often start with a "Table of Contents" block (a `<div
 * class="table-of-contents">` or `<nav id="TableOfContents">` listing every
 * section header), which produces a useless preview. Pick the first `<p>` that
 * survives [minParagraphLength] characters of plain text instead, and only fall
 * back to the stripped, length-capped body when no paragraph qualifies.
 *
 * Numeric and a handful of common named HTML entities (`&rsquo;`, `&ldquo;`,
 * `&amp;`, …) are decoded so the preview matches what the detail view renders.
 */
internal fun String.toEntrySummary(
    maxLength: Int = 400,
    minParagraphLength: Int = 80,
): String {
    val firstParagraph = firstNonTocParagraph(minParagraphLength)
    if (firstParagraph.isNotEmpty()) {
        return firstParagraph.takeSafely(maxLength)
    }

    return stripHtml().takeSafely(maxLength)
}

/** Caps the text without leaving half of a surrogate pair at the end. */
private fun String.takeSafely(maxLength: Int): String {
    if (length <= maxLength) return this
    var end = maxLength.coerceAtLeast(0)
    if (end > 0 && this[end - 1].isHighSurrogate()) end--
    return substring(0, end)
}

private fun String.firstNonTocParagraph(minLength: Int): String {
    if (isEmpty()) return ""

    // Remove non-prose blocks before looking for paragraphs, so a '<p>' inside
    // a script string or HTML comment is never picked as the summary.
    val prose = SCRIPT_OR_STYLE_REGEX.replace(this, " ")
    val cleaned = COMMENT_REGEX.replace(prose, " ")
    val withoutToc = TABLE_OF_CONTENTS_REGEX.replace(cleaned, " ")

    for (match in PARAGRAPH_REGEX.findAll(withoutToc)) {
        val text = match.groupValues[1].stripHtml()
        if (text.length >= minLength) {
            return text
        }
    }

    return ""
}

private val TABLE_OF_CONTENTS_REGEX = Regex(
    """<(?:div|nav)\b[^>]*?(?:(?:class\s*=\s*["'][^"']*table-of-contents[^"']*["'])|(?:id\s*=\s*["']TableOfContents["']))[^>]*>.*?</(?:div|nav)>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

private val SCRIPT_OR_STYLE_REGEX = Regex(
    """<(?:script|style)\b[^>]*>.*?</(?:script|style)\s*>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

private val COMMENT_REGEX = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)

private val PARAGRAPH_REGEX = Regex(
    """<p\b[^>]*>(.*?)</p>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

private fun String.stripHtml(): String {
    val decoded = this
        .replace(SCRIPT_OR_STYLE_REGEX, " ")
        .replace(COMMENT_REGEX, " ")
        .replace(TAG_REGEX, " ")
        .decodeHtmlEntities()
        .replace('\u00A0', ' ')
    // Some feeds double-encode their HTML, so tags and scripts appear only
    // after entity decoding. Strip that markup too without eating comparisons
    // like "x < y > z".
    return decoded
        .replace(SCRIPT_OR_STYLE_REGEX, " ")
        .replace(COMMENT_REGEX, " ")
        .replace(ENCODED_TAG_REGEX, " ")
        .replace(Regex("\\s+"), " ")
        .trim()
}

private val TAG_REGEX = Regex("""</?[A-Za-z](?:[^>"']|"[^"]*"|'[^']*')*>|<![^>]*>""")
private val ENCODED_TAG_REGEX =
    Regex("""</?[A-Za-z][A-Za-z0-9:-]*(?:[^>"']|"[^"]*"|'[^']*')*>""")
