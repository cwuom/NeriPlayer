package moe.ouom.neriplayer.core.player.audio.analysis

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricSheetTest {
    private val refrain = arrayOf("我们一起去看海", "直到天亮再回来")
    private val song = lines(
        "清晨的街道很安静", "路口有人在等车", *refrain,
        "午后的阳光很温柔", "窗台上猫在睡觉", *refrain
    )

    /** 奇数行晚半秒，真人打的时间轴不会分毫不差地等距 */
    private fun lines(vararg text: String) = text.mapIndexed { index, value -> TimedLyric(index * 4_000L + index % 2 * 500L, value) }

    private fun read(lyrics: List<TimedLyric>, title: String = "", duration: Float = 60f) =
        LyricSheetReader.read(lyrics, title, duration)

    @Test
    fun tooFewUsableLinesAreLeftToTheAudio() {
        assertNull(read(lines("只有一句")))
        assertNull(read(song.map { TimedLyric(it.startMs, "♪") }))
        assertNull("歌词时间超出了音频", read(song, duration = 20f))
        assertNull("行数多得不像一首歌", read(lines(*Array(600) { "第${it}句" }), duration = 3_000f))
    }

    /** 没有时间轴的歌词会被平摊到整首歌上再显示，这些时间不能拿来划分段落。 */
    @Test
    fun evenlySpreadPlainLyricsHaveNoTimeline() {
        fun spread(every: Long) = song.mapIndexed { index, line -> TimedLyric(index * every, line.text) }
        assertNull(read(spread(7_431L)))
        assertNull("另存为 LRC 时会取整到百分之一秒", read(spread(7_431L).map { it.copy(startMs = it.startMs / 10 * 10) }))
        assertNull("时长未知时全部落在开头", read(spread(0L)))
        assertNotNull("间隔整齐但没有铺满全曲，是真的时间轴", read(spread(4_000L)))
    }

    @Test
    fun repeatedLinesAreReportedAtEveryPlaceTheyAreSung() {
        val blocks = requireNotNull(read(song)).blocks.sortedBy(LyricBlock::start)
        assertArrayEquals(floatArrayOf(8f, 24f), blocks.map(LyricBlock::start).toFloatArray(), 1e-3f)
        assertArrayEquals(floatArrayOf(16f, 37.5f), blocks.map(LyricBlock::end).toFloatArray(), 1e-3f)
        assertTrue(blocks.all { it.lines == 2 })
    }

    @Test
    fun lineRepeatedWithinItsOwnSectionIsNotARefrain() {
        val echo = lines(
            "清晨的街道很安静", "清晨的街道很安静", "路口有人在等车", "路口有人在等车",
            "午后的阳光很温柔", "窗台上猫在睡觉", "灯火阑珊处回头", "旧时月色照谁家"
        )
        assertTrue(requireNotNull(read(echo)).blocks.isEmpty())
    }

    @Test
    fun linesSingingTheTitleAreMarked() {
        val titled = requireNotNull(read(song, "一起去看海 (Live)")).titled
        assertEquals(listOf(2, 6), titled.indices.filter { titled[it] })
        assertTrue("单字歌名太容易误中", requireNotNull(read(song, "海")).titled.none { it })
    }

    @Test
    fun pauseIsMeasuredInUsualLinesAndCapped() {
        val spaced = song.mapIndexed { index, line -> if (index < 4) line else TimedLyric(line.startMs + 4_000, line.text) }
        val sheet = requireNotNull(read(spaced))
        assertEquals(1f, sheet.pauseBefore(1), 1e-3f)
        assertEquals(7.5f / 4.5f, sheet.pauseBefore(4), 1e-3f)
        assertEquals(3f, sheet.pauseBefore(8), 1e-3f)
    }
}
