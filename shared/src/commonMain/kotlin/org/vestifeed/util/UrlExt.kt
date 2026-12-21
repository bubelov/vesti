package org.vestifeed.util

import io.ktor.http.Url

/** Parses [this] into an absolute HTTP(S) [Url], throwing when it is not one. */
fun String.toUrl(): Url = toUrlOrNull() ?: throw IllegalArgumentException("Not an HTTP(S) URL: $this")

/**
 * Prepends `https://` when [this] has no scheme, so a bare host such as
 * `bubelov.com` becomes `https://bubelov.com`. Already-schemed strings (the
 * common case of a pasted feed URL) are returned unchanged.
 */
fun String.withHttpsScheme(): String =
    if (contains("://")) this else "https://$this"

/**
 * Parses [this] into an absolute HTTP(S) [Url], or null when it is not one.
 *
 * Ktor's [Url] parser accepts a relative string and fills in a default host, so
 * the scheme is checked up front; this matches the old `toHttpUrlOrNull`, which
 * also rejected anything that was not an absolute HTTP(S) URL.
 */
fun String.toUrlOrNull(): Url? {
    val schemeEnd = indexOf("://")
    if (schemeEnd <= 0) return null
    when (substring(0, schemeEnd).lowercase()) {
        "http", "https" -> Unit
        else -> return null
    }
    return runCatching { Url(this) }.getOrNull()
}

/**
 * Resolves [href] against [baseUrl] into an absolute HTTP(S) URL.
 *
 * Handles absolute URLs, protocol-relative URLs, root-relative paths,
 * document-relative paths (including `.`/`..` segments and query-only
 * references), and drops bare fragments. Returns null when [href] is empty,
 * only a fragment, or when a relative reference has no usable HTTP(S) base.
 */
fun resolveHttpUrl(baseUrl: String?, href: String): String? {
    val raw = href.trim()
    if (raw.isEmpty()) return null

    val lower = raw.lowercase()
    if (lower.startsWith("http://") || lower.startsWith("https://")) {
        return raw.takeIf { it.toUrlOrNull() != null }
    }
    if (raw.startsWith("//")) {
        val scheme = baseUrl
            ?.substringBefore("://", "")
            ?.lowercase()
            ?.takeIf { it == "http" || it == "https" }
            ?: "https"
        return "$scheme:$raw".takeIf { it.toUrlOrNull() != null }
    }
    if (raw.startsWith("#")) return null
    // Another scheme such as javascript:, mailto: or data: is not a relative
    // path; resolving it against the base would only invent a bogus URL.
    val colon = raw.indexOf(':')
    val slash = raw.indexOf('/')
    if (colon > 0 && (slash < 0 || colon < slash)) return null

    val base = baseUrl?.trim().orEmpty()
    val baseSchemeEnd = base.indexOf("://")
    if (baseSchemeEnd <= 0) return null
    val baseNoFragment = base.substringBefore('#')
    val baseNoQuery = baseNoFragment.substringBefore('?')
    val authorityEnd = baseNoQuery.indexOf('/', baseSchemeEnd + 3).let {
        if (it < 0) baseNoQuery.length else it
    }
    val origin = baseNoQuery.substring(0, authorityEnd)
    val basePath = baseNoQuery.substring(authorityEnd).ifEmpty { "/" }

    val reference = raw.substringBefore('#')
    val target = when {
        reference.startsWith("?") -> basePath + reference
        reference.startsWith("/") -> reference
        else -> basePath.substringBeforeLast('/', "") + "/" + reference
    }
    val path = target.substringBefore('?')
    val query = if (target.contains('?')) "?" + target.substringAfter('?') else ""
    val resolved = origin + normalizePath(path) + query
    return resolved.takeIf { it.toUrlOrNull() != null }
}

private fun normalizePath(path: String): String {
    val parts = mutableListOf<String>()
    for (segment in path.split('/')) {
        when (segment) {
            "", "." -> Unit
            ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
            else -> parts.add(segment)
        }
    }
    val trailingSlash = path.endsWith("/") && parts.isNotEmpty()
    return "/" + parts.joinToString("/") + if (trailingSlash) "/" else ""
}
