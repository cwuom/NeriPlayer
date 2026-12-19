package moe.ouom.neriplayer.lyrics.parser

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlainLyricsTest {
    @Test
    fun `blank lines do not consume timing slots`() {
        val result = convertPlainLyricsToEntries("  first \n\n second \n \nthird", 10_000L)
        assertEquals(listOf("first", "second", "third"), result.map { it.text })
        assertEquals(listOf(0L, 3_333L, 6_666L), result.map { it.startTimeMs })
        assertEquals(listOf(3_333L, 6_666L, 10_000L), result.map { it.endTimeMs })
    }

    @Test
    fun `empty input has no synthesized entries`() {
        assertTrue(convertPlainLyricsToEntries(" \n\t\n", 10_000L).isEmpty())
    }

    @Test
    fun `missing duration retains text and bounds final timestamp`() {
        for (duration in listOf(0L, -1L)) {
            val result = convertPlainLyricsToEntries("first\nsecond", duration)
            assertEquals(listOf(0L, 0L), result.map { it.startTimeMs })
            assertEquals(listOf(0L, 1L), result.map { it.endTimeMs })
        }
    }

    @Test
    fun `evenly spread lines are recognized as untimed`() {
        val spread = convertPlainLyricsToEntries(List(40) { "line $it" }.joinToString("\n"), 233_456L)
        assertFalse(spread.hasRealLineTimes())
        // 去掉几行制作信息，再经过一次 LRC 的百分之一秒取整，仍然认得出
        val trimmed = spread.filterIndexed { index, _ -> index !in setOf(0, 1, 7, 20, 21, 22) }
            .map { it.copy(startTimeMs = it.startTimeMs / 10 * 10) }
        assertFalse(trimmed.hasRealLineTimes())
        assertFalse(convertPlainLyricsToEntries("a\nb\nc", 0L).hasRealLineTimes())
        assertFalse(emptyList<LyricEntry>().hasRealLineTimes())
    }

    @Test
    fun `ordinary timestamps are kept`() {
        fun entries(vararg starts: Long) = starts.map { LyricEntry("line", it, it + 1) }
        assertTrue(entries(1_000L, 5_000L).hasRealLineTimes())
        assertTrue(entries(12_340L, 16_900L, 20_150L, 24_810L, 29_000L).hasRealLineTimes())
        assertTrue(entries(1_000L, 1_000L, 5_000L, 5_000L, 9_000L).hasRealLineTimes())
        assertTrue(entries(9_000L, 5_000L, 1_000L, 13_000L).hasRealLineTimes())
    }

    @Test
    fun `lines that carry word times are timed however even they look`() {
        val spread = convertPlainLyricsToEntries("a\nb\nc\nd\ne", 20_000L)
        assertFalse(spread.map { it.copy(words = emptyList()) }.hasRealLineTimes())
        assertTrue(spread.map { it.copy(words = listOf(WordTiming(it.startTimeMs, it.endTimeMs, 1))) }.hasRealLineTimes())
    }
}
