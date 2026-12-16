package moe.ouom.neriplayer.core.player.audio.analysis

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricSheetTest {
    private val refrain = arrayOf("我们一起去看海", "直到天亮再回来")
    private val song = lines(
        "清晨的街道很安静", "路口有人在等车", *refrain,
        "午后的阳光很温柔", "窗台上猫在睡觉", *refrain
    )

    private fun lines(vararg text: String) = text.mapIndexed { index, value -> TimedLyric(index * 4_000L, value) }

    private fun read(lyrics: List<TimedLyric>, title: String = "", duration: Float = 60f) =
        LyricSheetReader.read(lyrics, title, duration)

    @Test
    fun tooFewUsableLinesAreLeftToTheAudio() {
        assertNull(read(lines("只有一句")))
        assertNull(read(song.map { TimedLyric(it.startMs, "♪") }))
        assertNull("歌词时间超出了音频", read(song, duration = 20f))
    }

    @Test
    fun repeatedLinesAreReportedAtEveryPlaceTheyAreSung() {
        val blocks = requireNotNull(read(song)).blocks.sortedBy(LyricBlock::start)
        assertArrayEquals(floatArrayOf(8f, 24f), blocks.map(LyricBlock::start).toFloatArray(), 1e-3f)
        assertArrayEquals(floatArrayOf(16f, 37f), blocks.map(LyricBlock::end).toFloatArray(), 1e-3f)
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
        assertEquals(2f, sheet.pauseBefore(4), 1e-3f)
        assertEquals(3f, sheet.pauseBefore(8), 1e-3f)
    }
}
