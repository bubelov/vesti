package org.vestifeed.ui

/**
 * Builds the "feed · author · time" line the entry cards show and the
 * "author · time" line the reader shows. Blank parts are skipped, and so are
 * repeats: a personal blog usually publishes every entry with the blog's own
 * name as the author, and printing the same name twice reads like a bug.
 * Comparison ignores case and surrounding whitespace.
 */
internal fun metaLine(vararg parts: String): String {
    val seen = mutableSetOf<String>()
    return parts
        .map(String::trim)
        .filter { it.isNotEmpty() && seen.add(it.lowercase()) }
        .joinToString(" · ")
}
