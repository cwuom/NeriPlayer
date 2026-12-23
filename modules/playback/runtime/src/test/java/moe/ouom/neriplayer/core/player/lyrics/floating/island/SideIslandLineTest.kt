package moe.ouom.neriplayer.core.player.lyrics.floating.island

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SideIslandLineTest {
    private val timed = LyricEntry(
        text = "微微笑",
        startTimeMs = 1_000L,
        endTimeMs = 4_000L,
        words = listOf(WordTiming(1_000L, 1_200L, 1), WordTiming(1_200L, 3_000L, 1), WordTiming(3_500L, 4_000L, 1))
    )

    @Test
    fun `word times decide which character is being sung`() {
        val line = SideIslandLine("微微笑", timed)

        assertTrue(line.wordTimed)
        assertEquals(0f, line.sungCharacters(500L), 0.01f)
        assertEquals(1f, line.sungCharacters(1_200L), 0.01f)
        assertEquals(1.5f, line.sungCharacters(2_100L), 0.01f)
        assertEquals(2f, line.sungCharacters(3_300L), 0.01f)
        assertEquals(SideIslandLine.ALL_SUNG, line.sungCharacters(4_000L))
    }

    @Test
    fun `lines without word times advance evenly`() {
        val line = SideIslandLine("微微笑啊", LyricEntry("微微笑啊", 1_000L, 5_000L))

        assertFalse(line.wordTimed)
        assertEquals(2f, line.sungCharacters(3_000L), 0.01f)
    }

    @Test
    fun `the lyric offset and leading spaces are taken into account`() {
        assertEquals(1.5f, SideIslandLine("微微笑", timed, offsetMs = 600L).sungCharacters(1_500L), 0.01f)
        val padded = SideIslandLine("ab", LyricEntry("  ab", 0L, 4_000L))
        assertEquals(1f, padded.sungCharacters(3_000L), 0.01f)
    }

    @Test
    fun `a line without times is shown in full`() {
        assertEquals(SideIslandLine.ALL_SUNG, SideIslandLine("微微笑").sungCharacters(0L))
    }

    @Test
    fun `the sung length follows the characters through words columns and gaps`() {
        val layout = VerticalLyricsLayout(emPx = 10f) { text -> text.sumOf { if (it.code < 0x250) 5.0 else 10.0 }.toFloat() }
        val text = "说 good bye，吧"
        val column = layout.layout(text, 500f).columns.single()

        assertEquals(listOf("说", "good bye", "，", "吧"), column.pieces.map { it.text })
        assertEquals(column.pieces.map { it.text }, column.pieces.map { text.substring(it.start, it.end) })
        assertEquals(0f, column.sungLength(0f), 0.01f)
        assertEquals(5.5f, column.sungLength(0.5f), 0.01f)
        val word = column.pieces[1]
        assertEquals(word.offset + word.advance / 2f, column.sungLength(6f), 0.01f)
        assertEquals(column.length, column.sungLength(SideIslandLine.ALL_SUNG), 0.01f)

        val columns = layout.layout("一二三四五六七八九十甲乙", 100f).columns
        assertEquals(columns[0].length, columns[0].sungLength(6f), 0.01f)
        assertEquals(0f, columns[1].sungLength(6f), 0.01f)
        assertTrue(columns[1].sungLength(7f) > 0f)
    }
}
