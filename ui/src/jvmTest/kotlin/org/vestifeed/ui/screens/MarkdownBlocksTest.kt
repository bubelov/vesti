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
}
