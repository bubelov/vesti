package org.vestifeed.util

import io.ktor.http.Url

/** Parses [this] into an absolute HTTP(S) [Url], throwing when it is not one. */
fun String.toUrl(): Url = toUrlOrNull() ?: throw IllegalArgumentException("Not an HTTP(S) URL: $this")

/**
 * Prepends `https://` when [this] has no scheme, so a bare host such as
 * `bubelov.com` becomes `https://bubelov.com`. Already-schemed strings (the
 * common case of a pasted feed URL) are returned unchanged.
 */
fun String.withHttpsScheme(): String {
    val trimmed = trim()
    return when {
        trimmed.startsWith("//") -> "https:$trimmed"
        SCHEME_PREFIX.containsMatchIn(trimmed) -> trimmed
        else -> "https://$trimmed"
    }
}

/** A leading `scheme://`; a `://` later in the path or query is not a scheme. */
private val SCHEME_PREFIX = Regex("^[A-Za-z][A-Za-z0-9+.-]*://")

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
    // Reject an empty or host-less authority up front: the Ktor parser fills
    // in a default host for a URL like "http://" instead of rejecting it.
    val authorityStart = schemeEnd + 3
    val authorityEnd = indexOfAny(charArrayOf('/', '?', '#'), authorityStart)
        .let { if (it < 0) length else it }
    val authority = substring(authorityStart, authorityEnd)
    if (authority.isEmpty()) return null
    val hostPort = authority.substringAfterLast('@')
    val host = if (hostPort.startsWith("[")) {
        val close = hostPort.indexOf(']')
        if (close <= 1) return null
        val suffix = hostPort.substring(close + 1)
        if (suffix.isNotEmpty()) {
            if (!suffix.startsWith(':') || suffix.length == 1) return null
            val portText = suffix.substring(1)
            if (!portText.all { it.isDigit() }) return null
            val port = portText.toIntOrNull() ?: return null
            if (port !in 1..65535) return null
        }
        hostPort.substring(1, close)
    } else {
        val colon = hostPort.indexOf(':')
        if (colon >= 0) {
            if (hostPort.indexOf(':', colon + 1) >= 0) return null
            val portText = hostPort.substring(colon + 1)
            if (!portText.all { it.isDigit() }) return null
            val port = portText.toIntOrNull() ?: return null
            if (port !in 1..65535) return null
        }
        hostPort.substringBefore(':')
    }
    if (host.isBlank()) return null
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
            ?.trim()
            ?.substringBefore("://", "")
            ?.lowercase()
            ?.takeIf { it == "http" || it == "https" }
            ?: "https"
        return "$scheme:$raw".takeIf { it.toUrlOrNull() != null }
    }
    if (raw.startsWith("#")) return null
    // Another scheme such as javascript:, mailto: or data: is not a relative
    // path; resolving it against the base would only invent a bogus URL. A
    // scheme only exists before the first '/', '?' or '#' — a colon in a query
    // (`?url=https://…`) or fragment is ordinary text, not a scheme.
    val delimiter = listOf(raw.indexOf('/'), raw.indexOf('?'), raw.indexOf('#'))
        .filter { it >= 0 }
        .minOrNull()
        ?: raw.length
    val colon = raw.indexOf(':')
    if (colon in 1 until delimiter) return null

    val base = baseUrl?.trim().orEmpty()
    val baseSchemeEnd = base.indexOf("://")
    if (baseSchemeEnd <= 0) return null
    val baseScheme = base.substring(0, baseSchemeEnd).lowercase()
    if (baseScheme != "http" && baseScheme != "https") return null
    val baseNoFragment = base.substringBefore('#')
    val baseNoQuery = baseNoFragment.substringBefore('?')
    val authorityEnd = baseNoQuery.indexOf('/', baseSchemeEnd + 3).let {
        if (it < 0) baseNoQuery.length else it
    }
    val origin = baseNoQuery.substring(0, authorityEnd)
    val basePath = baseNoQuery.substring(authorityEnd).ifEmpty { "/" }

    val fragmentIndex = raw.indexOf('#')
    val reference = if (fragmentIndex >= 0) raw.substring(0, fragmentIndex) else raw
    val fragment = if (fragmentIndex >= 0) raw.substring(fragmentIndex) else ""
    val target = when {
        reference.startsWith("?") -> basePath + reference
        reference.startsWith("/") -> reference
        else -> basePath.substringBeforeLast('/', "") + "/" + reference
    }
    val queryStart = target.indexOf('?')
    val path = if (queryStart >= 0) target.substring(0, queryStart) else target
    val query = if (queryStart >= 0) target.substring(queryStart) else ""
    val resolved = origin + normalizePath(path) + query + fragment
    return resolved.takeIf { it.toUrlOrNull() != null }
}

/** Removes `.` and `..` segments per RFC 3986 §5.2.4, preserving `//` and trailing `/`. */
private fun normalizePath(path: String): String {
    if (path.isEmpty()) return "/"
    val output = StringBuilder()
    var input = path
    while (input.isNotEmpty()) {
        when {
            input.startsWith("../") -> input = input.substring(3)
            input.startsWith("./") -> input = input.substring(2)
            input.startsWith("/./") -> input = "/" + input.substring(3)
            input == "/." -> input = "/"
            input.startsWith("/../") -> {
                input = "/" + input.substring(4)
                removeLastPathSegment(output)
            }
            input == "/.." -> {
                input = "/"
                removeLastPathSegment(output)
            }
            input == "." || input == ".." -> input = ""
            else -> {
                val searchFrom = if (input.startsWith("/")) 1 else 0
                val nextSlash = input.indexOf('/', searchFrom)
                val end = if (nextSlash < 0) input.length else nextSlash
                output.append(input, 0, end)
                input = input.substring(end)
            }
        }
    }
    return output.toString().ifEmpty { "/" }
}

private fun removeLastPathSegment(output: StringBuilder) {
    val lastSlash = output.lastIndexOf("/")
    output.setLength(if (lastSlash >= 0) lastSlash else 0)
}
