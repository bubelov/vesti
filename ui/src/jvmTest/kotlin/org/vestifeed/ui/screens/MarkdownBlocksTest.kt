package org.vestifeed.ui.screens

import kotlin.test.Test
import kotlin.test.assertEquals

class MarkdownBlocksTest {

    private fun paragraph(markdown: String): EntryBlock.Paragraph =
        parseMarkdownBlocks(markdown, baseUrl = null, title = null)
            .filterIsInstance<EntryBlock.Paragraph>()
            .single()

    @Test
    fun underscoresInLinkUrlsSurviveEmphasisStripping() {
        val block = paragraph("See [the post](https://example.com/foo__bar__baz) today.")

        assertEquals(
            listOf(LinkSpan(4, 12, "https://example.com/foo__bar__baz")),
            block.links,
        )
        assertEquals("See the post today.", block.text)
    }

    @Test
    fun asterisksInsideCodeSpansSurviveEmphasisStripping() {
        val block = paragraph("Run `a*b*c` now, not *this*.")

        assertEquals("Run a*b*c now, not this.", block.text)
    }

    @Test
    fun aLinkAndACodeSpanDoNotReplaceEachOther() {
        val block = paragraph("See [the post](https://example.com/x) and `a*b*c`.")

        assertEquals(
            listOf(LinkSpan(4, 12, "https://example.com/x")),
            block.links,
        )
        assertEquals("See the post and a*b*c.", block.text)
    }

    @Test
    fun markdownInsideACodeSpanStaysLiteral() {
        val block = paragraph("Use `[the post](https://example.com/x)` literally.")

        assertEquals(emptyList(), block.links)
        assertEquals("Use [the post](https://example.com/x) literally.", block.text)
    }

    @Test
    fun headingKeepsAMeaningfulTrailingHash() {
        assertEquals(
            listOf(EntryBlock.Heading(2, "C#")),
            parseMarkdownBlocks("## C#", baseUrl = null, title = null),
        )
        assertEquals(
            listOf(EntryBlock.Heading(2, "Title")),
            parseMarkdownBlocks("## Title ##", baseUrl = null, title = null),
        )
    }

    @Test
    fun standaloneImageUrlIsEscapedButPreserved() {
        assertEquals(
            listOf(EntryBlock.Image("https://example.com/a?x=1&y=2", "chart")),
            parseMarkdownBlocks(
                "![chart](https://example.com/a?x=1&y=2)",
                baseUrl = null,
                title = null,
            ),
        )
    }

    @Test
    fun fencedCodeKeepsItsLineBreaks() {
        val blocks = parseMarkdownBlocks(
            "```\nfirst <b>\nsecond\n```",
            baseUrl = null,
            title = null,
        )

        assertEquals(listOf(EntryBlock.Paragraph("first <b>\nsecond")), blocks)
    }

    @Test
    fun codeSpanKeepsLiteralAngleBrackets() {
        val block = paragraph("Use `<b>` literally.")

        assertEquals("Use <b> literally.", block.text)
    }
}
