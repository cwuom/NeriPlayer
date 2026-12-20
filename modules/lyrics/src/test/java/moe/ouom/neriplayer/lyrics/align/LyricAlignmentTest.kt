package moe.ouom.neriplayer.lyrics.align

import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricAlignmentTest {
    private fun timed(vararg lines: Pair<Long, String>): List<LyricEntry> = lines.mapIndexed { index, (start, text) ->
        LyricEntry(text, start, lines.getOrNull(index + 1)?.first ?: (start + 4_000))
    }

    /** 从 [startMs] 开始，每个字唱 300 毫秒 */
    private fun sung(entryIndex: Int, text: String, startMs: Int, trusted: Boolean = true) = AlignedLyricLine(
        entryIndex = entryIndex,
        unitEnds = IntArray(text.length) { it + 1 },
        startMs = IntArray(text.length) { startMs + it * 300 },
        endMs = IntArray(text.length) { startMs + (it + 1) * 300 },
        trusted = trusted
    )

    @Test
    fun `words follow the singing and the line may appear earlier`() {
        val entries = timed(10_000L to "你好吗", 15_000L to "我很好")
        val aligned = applyLyricAlignment(
            entries,
            LyricAlignment(listOf(sung(0, "你好吗", 10_100), sung(1, "我很好", 14_900)), 0, timed = true),
            lyricOffsetMs = 1_000
        ).lyrics
        // 界面用播放位置加偏移查歌词，11100 正好在唱到 10100 时点亮
        assertEquals(listOf(11_100L, 11_400L, 11_700L), aligned[0].words?.map { it.startTimeMs })
        assertEquals(listOf(1, 1, 1), aligned[0].words?.map { it.charCount })
        assertEquals(10_100L, aligned[0].startTimeMs)
        assertEquals(12_000L, aligned[0].endTimeMs)
    }

    @Test
    fun `a line never takes over before the previous one is finished`() {
        val entries = timed(10_000L to "你好吗", 11_000L to "我很好")
        val aligned = applyLyricAlignment(
            entries,
            LyricAlignment(listOf(sung(0, "你好吗", 10_000), sung(1, "我很好", 11_200)), 0, timed = true),
            lyricOffsetMs = 1_000
        ).lyrics
        assertEquals(aligned[0].words!!.last().endTimeMs, aligned[1].startTimeMs)
        assertTrue(aligned[1].startTimeMs <= aligned[1].words!!.first().startTimeMs)
    }

    @Test
    fun `lines that were not matched move with the rest and stay in order`() {
        val entries = timed(8_000L to "你", 12_000L to "听不清", 20_000L to "我", 24_000L to "他")
        val aligned = applyLyricAlignment(
            entries,
            LyricAlignment(
                listOf(sung(0, "你", 10_000), sung(1, "听不清", 3_000, trusted = false), sung(2, "我", 13_500), sung(3, "他", 26_000)),
                offsetMs = 2_000,
                timed = true
            ),
            lyricOffsetMs = 0
        ).lyrics
        assertNull(aligned[1].words)
        // 本来该在 14000，后一行 13500 就唱了，不能排到它后面
        assertEquals(13_500L, aligned[1].startTimeMs)
        assertEquals(listOf(10_000L, 13_500L, 13_500L, 26_000L), aligned.map { it.startTimeMs })
    }

    @Test
    fun `an unmatched line keeps its own words and moves with the closest matched one`() {
        val words = listOf(WordTiming(12_000, 12_400, 1), WordTiming(12_400, 13_000, 2))
        val entries = timed(8_000L to "你", 12_000L to "听不清", 20_000L to "我").map { it.copy(words = words.map { word -> word.at(it.startTimeMs) }) }
        val alignment = LyricAlignment(
            // 中间断开过，前面晚半秒，后面晚五秒
            listOf(sung(0, "你", 8_500), sung(1, "听不清", 3_000, trusted = false), sung(2, "我", 25_000)),
            offsetMs = 5_000,
            timed = true
        )

        val aligned = applyLyricAlignment(entries, alignment, lyricOffsetMs = 100).lyrics

        assertEquals(listOf(12_600L, 13_000L), aligned[1].words?.map { it.startTimeMs })
        assertEquals(13_600L, aligned[1].endTimeMs)
        assertEquals(listOf(1, 2), aligned[1].words?.map { it.charCount })
        assertEquals(12_500L, aligned[1].startTimeMs)
        assertEquals(listOf(25_100L), aligned[2].words?.map { it.startTimeMs })
    }

    @Test
    fun `words that would contradict the matched lines around them are not shown`() {
        val words = listOf(WordTiming(12_000, 12_400, 1), WordTiming(12_400, 13_000, 2))
        val entries = timed(8_000L to "你", 12_000L to "听不清", 20_000L to "我").map { it.copy(words = words.map { word -> word.at(it.startTimeMs) }) }
        fun unmatched(before: Int, after: Int) = applyLyricAlignment(
            entries,
            LyricAlignment(listOf(sung(0, "你", before), sung(2, "我", after)), offsetMs = 0, timed = true),
            lyricOffsetMs = 0
        ).lyrics.let { it[1] }

        // 跟着前一行挪到 17000，后一行 14000 就唱了
        val late = unmatched(before = 13_000, after = 14_000)
        assertNull(late.words)
        assertEquals(14_000L, late.startTimeMs)

        // 第一个字还来得及，第二个字 17400 才唱，后一行 17200 已经开始了
        assertNull(unmatched(before = 13_000, after = 17_200).words)

        val fits = unmatched(before = 13_000, after = 24_000)
        assertEquals(listOf(17_000L, 17_400L), fits.words?.map { it.startTimeMs })
        assertEquals(17_000L, fits.startTimeMs)
    }

    @Test
    fun `kept words end before the next line is sung`() {
        val words = listOf(WordTiming(12_000, 12_400, 1), WordTiming(12_400, 16_000, 2))
        val entries = timed(8_000L to "你", 12_000L to "听不清", 20_000L to "我").map { it.copy(words = words.map { word -> word.at(it.startTimeMs) }) }

        val (_, kept, next) = applyLyricAlignment(
            entries,
            LyricAlignment(listOf(sung(0, "你", 8_000), sung(2, "我", 14_000)), offsetMs = 0, timed = true),
            lyricOffsetMs = 200
        ).lyrics

        assertEquals(listOf(12_200L, 12_600L), kept.words?.map { it.startTimeMs })
        assertEquals(listOf(12_600L, 14_200L), kept.words?.map { it.endTimeMs })
        assertEquals(14_200L, kept.endTimeMs)
        // 后一行本来可以提前 200 毫秒出现，但前一行还没唱完
        assertEquals(14_200L, next.startTimeMs)
    }

    @Test
    fun `an unmatched line moves with its part of the song when the recording was cut`() {
        // 前六行偏移是零，后四行早了二十秒；最后一行没听清
        val entries = timed(*Array(10) { (it + 1) * 10_000L to "词" })
        fun alignment(matched: List<Int>) = LyricAlignment(
            matched.map { sung(it, "词", ((it + 1) * 10_000L - if (it < 6) 0 else 20_000).toInt()) }, offsetMs = 0, timed = true
        )

        assertEquals(80_000L, applyLyricAlignment(entries, alignment((0..8).toList()), 0).lyrics[9].startTimeMs)
        // 只有一行这样，多半是那一行自己写错了
        assertEquals(100_000L, applyLyricAlignment(entries, alignment(listOf(0, 1, 2, 3, 4, 5, 8)), 0).lyrics[9].startTimeMs)
        assertEquals(30_000L, applyLyricAlignment(entries, alignment(listOf(0, 1, 3, 4)), 0).lyrics[2].startTimeMs)
    }

    private fun WordTiming.at(lineStartMs: Long) =
        copy(startTimeMs = startTimeMs - 12_000 + lineStartMs, endTimeMs = endTimeMs - 12_000 + lineStartMs)

    @Test
    fun `untimed lines spread between the ones that were found`() {
        val entries = List(5) { LyricEntry("词", it * 20_000L, (it + 1) * 20_000L) }
        val aligned = applyLyricAlignment(
            entries,
            LyricAlignment(
                listOf(sung(1, "词", 30_000), sung(3, "词", 50_300)),
                offsetMs = null,
                timed = false
            ),
            lyricOffsetMs = 0
        ).lyrics
        assertEquals(listOf(0L, 30_000L, 30_300L, 50_300L, 50_600L), aligned.map { it.startTimeMs })
        assertEquals(100_000L, aligned.last().endTimeMs)
        assertEquals(listOf(false, true, false, true, false), aligned.map { !it.words.isNullOrEmpty() })
    }

    @Test
    fun `an untimed line too unclear for words still appears where it was heard`() {
        val entries = List(3) { LyricEntry("词", it * 20_000L, (it + 1) * 20_000L) }
        val aligned = applyLyricAlignment(
            entries,
            LyricAlignment(
                listOf(sung(0, "词", 5_000), sung(1, "词", 8_200, trusted = false), sung(2, "词", 30_000)),
                offsetMs = null,
                timed = false
            ),
            lyricOffsetMs = 0
        ).lyrics
        assertEquals(listOf(5_000L, 8_200L, 30_000L), aligned.map { it.startTimeMs })
        assertNull(aligned[1].words)
    }

    @Test
    fun `translation on its own line joins the sung line`() {
        val entries = timed(1_000L to "さよなら", 1_000L to "再见", 5_000L to "またね", 5_000L to "下次见", 9_000L to "ね")
        val aligned = applyLyricAlignment(
            entries,
            LyricAlignment(listOf(sung(0, "さよなら", 1_500), sung(2, "またね", 0, trusted = false), sung(4, "ね", 9_500)), 500, true),
            lyricOffsetMs = 0
        ).lyrics
        assertEquals(listOf("さよなら", "またね", "下次见", "ね"), aligned.map { it.text })
        assertEquals("再见", aligned[0].translation)
        // 没有逐字时间的仍是时间相同的两行，界面会合并显示
        assertEquals(aligned[1].startTimeMs, aligned[2].startTimeMs)
        assertEquals(5_500L, aligned[1].startTimeMs)
    }

    @Test
    fun `a translation the lyrics already carry is kept`() {
        val entries = timed(1_000L to "さよなら", 1_000L to "再见", 5_000L to "またね")
            .mapIndexed { index, entry -> if (index == 0) entry.copy(translation = "别了") else entry }
        val aligned = applyLyricAlignment(
            entries,
            LyricAlignment(listOf(sung(0, "さよなら", 1_500), sung(2, "またね", 5_500)), 500, true),
            lyricOffsetMs = 0
        ).lyrics
        assertEquals(listOf("さよなら", "またね"), aligned.map { it.text })
        assertEquals("别了", aligned[0].translation)
    }

    @Test
    fun `results read back from storage equal the first ones`() {
        val entries = timed(1_000L to "你好", 5_000L to "再见")
        fun aligned(startMs: Int) =
            applyLyricAlignment(entries, LyricAlignment(listOf(sung(0, "你好", startMs), sung(1, "再见", 5_200)), 0, true), 0)
        assertEquals(aligned(1_200), aligned(1_200))
        assertEquals(aligned(1_200).hashCode(), aligned(1_200).hashCode())
        assertNotEquals(aligned(1_200), aligned(1_300))
        assertNotEquals(aligned(1_200), aligned(1_200).lyrics)
    }

    @Test
    fun `separate translations follow their line`() {
        val entries = timed(1_000L to "hello", 5_000L to "goodbye", 9_000L to "again")
        val aligned = applyLyricAlignment(
            entries,
            LyricAlignment(listOf(sung(0, "hello", 3_000), sung(1, "goodbye", 7_200), sung(2, "again", 11_000)), 2_000, true),
            lyricOffsetMs = 0
        )
        val translations = aligned.follow(timed(1_000L to "你好", 5_000L to "再见", 9_000L to "又一次"))
        assertEquals(listOf("你好", "再见", "又一次"), translations.map { it.text })
        assertEquals(aligned.lyrics.map { it.startTimeMs }, translations.map { it.startTimeMs })
    }

    @Test
    fun `times before the song starts are clamped`() {
        val aligned = applyLyricAlignment(
            timed(0L to "你", 5_000L to "我"),
            LyricAlignment(listOf(sung(0, "你", 100), sung(1, "我", 5_000)), 0, true),
            lyricOffsetMs = -500
        ).lyrics
        assertEquals(0L, aligned[0].startTimeMs)
        assertEquals(0L, aligned[0].words!!.first().startTimeMs)
        assertTrue(aligned.all { it.endTimeMs >= it.startTimeMs })
    }

    @Test
    fun `a stray matched line is not enough to change the lyrics`() {
        fun alignment(matched: Int) =
            LyricAlignment(List(20) { sung(it, "词", it * 1_000, trusted = it < matched) }, null, timed = true)
        assertFalse(alignment(0).usable)
        assertFalse(alignment(1).usable)
        assertTrue(alignment(2).usable)
    }
}
