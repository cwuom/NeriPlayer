package moe.ouom.neriplayer.mod.page

import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTextTest {
    private fun spans(text: String) = MarkdownText.spans(text)

    @Test
    fun paragraphsAreTakenApart() {
        val made = MarkdownText.parse("## Title ##\none\ntwo\n\n- a\n  - b\n2. c\n> said\n```kotlin\nval x = *1*\n\n```\nend")
        assertEquals(
            listOf(
                ParagraphKind.Heading to "Title", ParagraphKind.Body to "one\ntwo", ParagraphKind.Item to "a", ParagraphKind.Item to "b",
                ParagraphKind.Item to "c", ParagraphKind.Quote to "said", ParagraphKind.Code to "val x = *1*\n", ParagraphKind.Body to "end"
            ),
            made.map { it.kind to it.text }
        )
        assertEquals(listOf(2, 0, 0, 1, 0), made.take(5).map(PageParagraph::level))
        assertEquals(listOf("•", "•", "2."), made.subList(2, 5).map(PageParagraph::marker))
        assertEquals("a fence that never ends", "x", MarkdownText.parse("```\nx").single().text)
    }

    @Test
    fun marksCanBeInsideEachOther() {
        assertEquals(
            listOf(PageSpan("a "), PageSpan("b ", bold = true), PageSpan("c", bold = true, italic = true), PageSpan(" d "), PageSpan("e", strike = true), PageSpan(" "), PageSpan("*f*", code = true)),
            spans("a **b *c*** d ~~e~~ `*f*`").let { made -> made.filter { it.text.isNotEmpty() } }
        )
        assertEquals(listOf(PageSpan("under", italic = true), PageSpan(" "), PageSpan("two", bold = true)), spans("_under_ __two__"))
    }

    @Test
    fun ordinaryTextStaysAsItIs() {
        for (text in listOf("2 * 3 * 4", "snake_case_name", "a ** b", "[no link]", "[](x)", "[a](javascript:alert(1))", "<b>x</b>", "**", "*")) {
            assertEquals(text, spans(text).joinToString("", transform = PageSpan::text))
            assertTrue(text, spans(text).all { it == PageSpan(it.text) })
        }
        assertEquals("*x*", spans("\\*x\\*").joinToString("", transform = PageSpan::text))
        val deep = "**~~".repeat(40) + "x" + "~~**".repeat(40)
        assertTrue(spans(deep).isNotEmpty())
    }

    @Test
    fun linksGoToTheWebOrToAPageOfTheMod() {
        val (site, _, page) = spans("[the **site**](https://example.com/a) [mine](page:more)").let { made -> Triple(made.first(), Unit, made.last()) }
        assertEquals("https://example.com/a", site.url)
        assertEquals(ModPageTarget("more"), page.action?.open)
        assertTrue(spans("[the **site**](https://example.com/a)").last().let { it.bold && it.url != null })
    }
}
