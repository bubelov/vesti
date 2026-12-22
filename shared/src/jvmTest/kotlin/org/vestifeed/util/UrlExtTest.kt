package org.vestifeed.util

import org.junit.Assert.assertEquals
import org.junit.Test

class UrlExtTest {

    @Test
    fun withHttpsScheme_prependsSchemeToBareHost() {
        assertEquals("https://bubelov.com", "bubelov.com".withHttpsScheme())
    }

    @Test
    fun withHttpsScheme_prependsSchemeToHostAndPath() {
        assertEquals("https://bubelov.com/feed.xml", "bubelov.com/feed.xml".withHttpsScheme())
    }

    @Test
    fun withHttpsScheme_leavesHttpsUrlUnchanged() {
        assertEquals("https://example.com/feed.xml", "https://example.com/feed.xml".withHttpsScheme())
    }

    @Test
    fun withHttpsScheme_leavesHttpUrlUnchanged() {
        assertEquals("http://example.com/feed.xml", "http://example.com/feed.xml".withHttpsScheme())
    }

    @Test
    fun withHttpsScheme_thenToUrlAcceptsBareHost() {
        val url = "bubelov.com".withHttpsScheme().toUrl()
        assertEquals("https", url.protocol.name)
        assertEquals("bubelov.com", url.host)
    }

    @Test
    fun withHttpsScheme_handlesProtocolRelativeInput() {
        assertEquals("https://example.com/feed.xml", "//example.com/feed.xml".withHttpsScheme())
        assertEquals("https://example.com/feed.xml", "  https://example.com/feed.xml  ".withHttpsScheme())
        assertEquals("https://example.com", "  example.com  ".withHttpsScheme())
    }

    @Test
    fun toUrlOrNull_rejectsMissingOrHostlessAuthority() {
        assertEquals(null, "http://".toUrlOrNull())
        assertEquals(null, "https:///path".toUrlOrNull())
        assertEquals(null, "http://:8080/path".toUrlOrNull())
        assertEquals("example.com", "https://user@example.com/x".toUrlOrNull()?.host)
        assertEquals(null, "https://[::1]foo/x".toUrlOrNull())
        assertEquals(null, "https://example.com:0/x".toUrlOrNull())
        assertEquals("[::1]", "https://[::1]:8443/x".toUrlOrNull()?.host)
    }

    @Test
    fun resolveHttpUrl_resolvesRelativeAndQueryReferences() {
        val base = "https://example.com/blog/2026/post/"
        assertEquals(
            "https://example.com/blog/2026/post/img/x.jpg",
            resolveHttpUrl(base, "img/x.jpg"),
        )
        assertEquals(
            "https://example.com/blog/2026/img/x.jpg",
            resolveHttpUrl(base, "../img/x.jpg"),
        )
        assertEquals("https://example.com/img/x.jpg", resolveHttpUrl(base, "/img/x.jpg"))
        assertEquals(
            "https://example.com/blog/2026/post/?page=2",
            resolveHttpUrl(base, "?page=2"),
        )
        assertEquals(
            "https://example.com/blog/2026/post/?url=https://other.test/a",
            resolveHttpUrl(base, "?url=https://other.test/a"),
        )
        assertEquals("https://cdn.example.com/x.jpg", resolveHttpUrl(base, "//cdn.example.com/x.jpg"))
    }

    @Test
    fun resolveHttpUrl_normalizesDotSegmentsAndKeepsFragments() {
        val base = "https://example.com/a/b/page.html"
        assertEquals("https://example.com/a/b/", resolveHttpUrl(base, "."))
        assertEquals("https://example.com/a/", resolveHttpUrl(base, ".."))
        assertEquals("https://example.com/a/b/", resolveHttpUrl(base, "../b/"))
        assertEquals(
            "https://example.com/a/b/next.html#section",
            resolveHttpUrl(base, "next.html#section"),
        )
    }

    @Test
    fun resolveHttpUrl_rejectsBareFragmentsOtherSchemesAndMissingBase() {
        val base = "https://example.com/a/b"
        assertEquals(null, resolveHttpUrl(base, "#section"))
        assertEquals(null, resolveHttpUrl(base, "javascript:alert(1)"))
        assertEquals(null, resolveHttpUrl(base, "data:text/plain,hi"))
        assertEquals(null, resolveHttpUrl(null, "/root"))
        assertEquals(null, resolveHttpUrl("not a url", "next.html"))
    }
}
