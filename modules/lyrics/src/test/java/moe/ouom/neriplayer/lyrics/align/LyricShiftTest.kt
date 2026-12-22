package moe.ouom.neriplayer.lyrics.align

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricShiftTest {
    private val text = "hello bright world"

    /** 唱到每个词的时间，相对一行的开头 */
    private val sungAt = listOf(0, 400, 1_100)

    private fun aligned(index: Int, trusted: Boolean = true) = AlignedLyricLine(
        entryIndex = index,
        unitEnds = intArrayOf(5, 12, 18),
        startMs = IntArray(3) { lineStart(index) + sungAt[it] },
        endMs = IntArray(3) { lineStart(index) + sungAt[it] + 300 },
        trusted = trusted
    )

    private fun lineStart(index: Int) = 10_000 + index * 4_000

    /** 歌词写的时间比唱的早 [earlyMs]；行首另外早 [leadMs]，逐字歌词的行常常提前出现 */
    private fun written(index: Int, earlyMs: Long, leadMs: Long = 0L, words: Boolean = true): LyricEntry {
        val start = lineStart(index) - earlyMs
        val timings = listOf(6 to 0, 7 to 1, 5 to 2).map { (length, word) ->
            WordTiming(start + sungAt[word], start + sungAt[word] + 300L, length)
        }
        return LyricEntry(text, start - leadMs, start + 2_000L, timings.takeIf { words })
    }

    private fun shift(entries: List<LyricEntry>, lines: List<AlignedLyricLine>, timed: Boolean = true) =
        measureLyricShift(entries, LyricAlignment(lines, 0, timed))

    @Test
    fun `words are compared one by one even when the two sides cut the spaces differently`() {
        val entries = List(6) { written(it, earlyMs = 320L, leadMs = 900L) }

        assertEquals(320L, shift(entries, List(6, ::aligned)))
    }

    @Test
    fun `moving the lyrics keeps the words and the lead of each line`() {
        val entries = List(3) { written(it, earlyMs = 320L, words = it != 1) } +
            LyricEntry("你好明亮的世界", lineStart(2) - 320L, lineStart(2) + 1_680L)

        val moved = applyLyricShift(entries, shiftMs = 320L, lyricOffsetMs = 500L)

        // 字在唱到的那一刻亮，行仍旧提前半秒出现
        assertEquals(lineStart(0) + 500L, moved.lyrics[0].words?.first()?.startTimeMs)
        assertEquals(300L, moved.lyrics[0].words?.first()?.let { it.endTimeMs - it.startTimeMs })
        assertEquals(listOf(0, 1, 2).map { lineStart(it).toLong() }, moved.lyrics.take(3).map { it.startTimeMs })
        assertEquals(moved.lyrics[2].startTimeMs, moved.lyrics[1].endTimeMs)
        // 翻译跟着原文走
        val translation = moved.follow(listOf(LyricEntry("世界你好", entries[0].startTimeMs, entries[0].endTimeMs)))
        assertEquals(moved.lyrics[0].startTimeMs, translation.single().startTimeMs)
    }

    @Test
    fun `lyrics without words are compared by the start of the line`() {
        val errors = listOf(-120L, 60L, 0L, 90L, -40L, 4_000L)
        val entries = errors.mapIndexed { index, error -> written(index, earlyMs = -500L + error, words = false) }

        // 错得很远的那一行不算
        assertEquals(-500L, shift(entries, List(6, ::aligned)))
    }

    @Test
    fun `lines that were not matched have no say`() {
        val entries = List(6) { written(it, earlyMs = if (it % 2 == 0) 100L else 2_000L) }

        assertEquals(100L, shift(entries, List(6) { aligned(it, trusted = it % 2 == 0) }))
    }

    @Test
    fun `an aside that was not sung does not count`() {
        val words = listOf(WordTiming(10_000L, 10_300L, 1), WordTiming(10_400L, 10_700L, 2), WordTiming(10_700L, 11_000L, 2))
        val entry = LyricEntry("你（好好）", 10_000L, 11_000L, words)
        // 没唱的垫词接在前一个字后面，时间是估的
        val line = AlignedLyricLine(0, intArrayOf(1, 3, 5), intArrayOf(10_000, 10_040, 10_060), intArrayOf(10_040, 10_060, 10_080), true)

        assertEquals(0L, line.shiftFrom(entry))
    }

    @Test
    fun `a space timed on its own is not taken for the next word`() {
        val words = listOf(WordTiming(10_000L, 10_300L, 5), WordTiming(10_300L, 10_900L, 1), WordTiming(10_900L, 11_300L, 6))
        val line = AlignedLyricLine(0, intArrayOf(6, 12), intArrayOf(10_100, 11_000), intArrayOf(10_500, 11_300), true)

        assertEquals(100L, line.shiftFrom(LyricEntry("hello bright", 10_000L, 11_300L, words)))
    }

    @Test
    fun `no single number is given when the lyrics break in the middle`() {
        val entries = List(10) { written(it, earlyMs = if (it < 7) 100L else 3_000L) }

        assertNull(shift(entries, List(10, ::aligned)))
    }

    @Test
    fun `a few lines that are wrong in the same way do not count as a break`() {
        fun shiftOf(wrong: Int) = shift(List(20) { written(it, earlyMs = if (it in 8 until 8 + wrong) 3_000L else 100L) }, List(20, ::aligned))

        assertEquals(100L, shiftOf(wrong = 2))
        assertNull(shiftOf(wrong = 3))
    }

    @Test
    fun `a small break or a slow drift is not averaged away`() {
        fun shiftOf(early: (Int) -> Long) = shift(List(20) { written(it, early(it)) }, List(20, ::aligned))

        assertNull(shiftOf { if (it < 10) 0L else 480L })
        assertNull(shiftOf { it * 25L })
        // 每一行各差一点，不是断开
        assertEquals(302L, shiftOf { 300L + (it * 7 % 5 - 2) * 10L + if (it % 2 == 0) 5L else 0L })
    }

    @Test
    fun `the beginning alone does not decide for the rest of the song`() {
        val entries = List(12) { written(it, earlyMs = 100L) }

        assertNull(shift(entries, List(12) { aligned(it, trusted = it < 5) }))
        assertEquals(100L, shift(entries, List(12) { aligned(it, trusted = it % 3 == 0) }))
    }

    @Test
    fun `no number is given when the lines disagree or are too few`() {
        val scattered = List(10) { written(it, earlyMs = it * 400L) }
        assertNull(shift(scattered, List(10, ::aligned)))

        assertNull(shift(List(2) { written(it, 0L) }, List(2, ::aligned)))
        assertNull(shift(List(6) { written(it, 0L) }, List(6, ::aligned), timed = false))
    }

    @Test
    fun `words that never start together fall back to the line`() {
        val entry = LyricEntry("你好吗", 9_800L, 12_000L, listOf(WordTiming(9_800L, 10_000L, 0)))
        val line = AlignedLyricLine(0, intArrayOf(1, 2, 3), intArrayOf(10_000, 10_500, 11_000), intArrayOf(1, 2, 3), true)

        assertEquals(200L, line.shiftFrom(entry))
    }
}
