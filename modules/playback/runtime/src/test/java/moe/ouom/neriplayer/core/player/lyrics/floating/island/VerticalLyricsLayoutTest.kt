package moe.ouom.neriplayer.core.player.lyrics.floating.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VerticalLyricsLayoutTest {
    private val layout = VerticalLyricsLayout(emPx = 10f) { text ->
        text.sumOf { if (it.code < 0x250) 5.0 else 10.0 }.toFloat()
    }

    @Test
    fun `chinese lines run down one character at a time`() {
        val lyrics = layout.layout("微微笑", 200f)

        val pieces = lyrics.columns.single().pieces
        assertEquals(listOf("微", "微", "笑"), pieces.map { it.text })
        assertTrue(pieces.all { it.glyph == VerticalGlyph.Upright })
        assertEquals(listOf(0f, 11f, 22f), pieces.map { it.offset })
        assertEquals(33f, lyrics.length)
    }

    @Test
    fun `english lines are turned as one piece`() {
        val piece = layout.layout("Say goodbye now", 200f).columns.single().pieces.single()

        assertEquals("Say goodbye now", piece.text)
        assertEquals(VerticalGlyph.Sideways, piece.glyph)
        assertEquals(75f, piece.advance)
    }

    @Test
    fun `english words inside a chinese line are turned separately`() {
        val pieces = layout.layout("说 goodbye 吧", 200f).columns.single().pieces

        assertEquals(listOf("说", "goodbye", "吧"), pieces.map { it.text })
        assertEquals(
            listOf(VerticalGlyph.Upright, VerticalGlyph.Sideways, VerticalGlyph.Upright),
            pieces.map { it.glyph }
        )
        assertTrue(pieces[1].offset > pieces[0].offset + pieces[0].advance)
    }

    @Test
    fun `punctuation small kana and brackets get their vertical forms`() {
        val pieces = layout.layout("「きっと」，ラー", 200f).columns.single().pieces

        assertEquals(
            listOf(
                "「" to VerticalGlyph.Sideways,
                "き" to VerticalGlyph.Upright,
                "っ" to VerticalGlyph.SmallKana,
                "と" to VerticalGlyph.Upright,
                "」" to VerticalGlyph.Sideways,
                "，" to VerticalGlyph.Raised,
                "ラ" to VerticalGlyph.Upright,
                "ー" to VerticalGlyph.Sideways
            ),
            pieces.map { it.text to it.glyph }
        )
    }

    @Test
    fun `a line that does not fit is split into two even columns`() {
        val lyrics = layout.layout("一二三四五六七八九十甲乙", 100f)

        assertEquals(listOf(6, 6), lyrics.columns.map { it.pieces.size })
        assertTrue(lyrics.length <= 100f)
        assertEquals("一二三四五六七八九十甲乙", lyrics.shownText())
    }

    @Test
    fun `a very long line ends with an ellipsis and never exceeds the limit`() {
        val lyrics = layout.layout("一二三四五六七八九十".repeat(4), 100f)

        assertEquals(2, lyrics.columns.size)
        assertEquals("…", lyrics.columns.last().pieces.last().text)
        assertTrue(lyrics.columns.all { it.length <= 100f })
    }

    @Test
    fun `one endless word is broken instead of running off the island`() {
        val lyrics = layout.layout("a".repeat(30), 100f)

        assertEquals(2, lyrics.columns.size)
        assertTrue(lyrics.columns.all { it.length <= 100f })
        assertEquals("a".repeat(30), lyrics.shownText())
    }

    @Test
    fun `emoji sequences and combining marks stay whole`() {
        val pieces = layout.layout("好👍🏻é", 200f).columns.single().pieces

        assertEquals("好", pieces.first().text)
        assertEquals("好👍🏻é", pieces.joinToString("") { it.text })
        assertTrue(pieces.none { it.text.last().isHighSurrogate() })
    }

    @Test
    fun `blank text has no columns`() {
        assertEquals(emptyList<VerticalColumn>(), layout.layout("   ", 100f).columns)
        assertEquals(0f, layout.layout("", 100f).length)
    }

    @Test
    fun `any english in a line makes the whole line read across`() {
        listOf("I keep on falling", "Любовь моя", "说 goodbye 吧 baby", "说goodbye吧", "99 次")
            .forEach { assertTrue(it, readsAcross(it)) }
        listOf("微微笑", "きっと大丈夫", "사랑해", "啊——", "♪", "……", "").forEach { assertFalse(it, readsAcross(it)) }
    }

    @Test
    fun `a line that fits exactly stays in one column`() {
        assertEquals(1, layout.layout("一二三", 33f).columns.size)
        assertEquals(2, layout.layout("一二三", 32f).columns.size)
    }

    @Test
    fun `symbols and full width characters stand upright and their neighbours are turned`() {
        listOf("\u303F", "\uFF01", "\uFF60", "\u2600", "\u27BF", "\uD83C\uDC00").forEach {
            assertEquals(it, VerticalGlyph.Upright, glyphOf(it))
        }
        listOf("\uFF61", "\uFF00", "\u25FF", "\u27C0").forEach { assertEquals(it, VerticalGlyph.Sideways, glyphOf(it)) }
    }

    private fun glyphOf(text: String) = layout.layout(text, 200f).columns.single().pieces.single().glyph

    private fun VerticalLyrics.shownText() = columns.joinToString("") { column ->
        column.pieces.joinToString("") { it.text }
    }
}
