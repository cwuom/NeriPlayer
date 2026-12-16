package moe.ouom.neriplayer.core.player.audio.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChorusWindowsTest {
    private val features by lazy {
        SyntheticSong(120f, listOf(SongSection(20, listOf(0, 5), listOf(0, 4, 7), 0.6f, drums = true))).features()
    }

    private fun sheet(vararg starts: Float) = LyricSheet(starts, BooleanArray(starts.size), emptyList())

    @Test
    fun windowsStartAndEndOnLyricLines() {
        val starts = floatArrayOf(0f, 4f, 8f, 12f, 16f, 20f)
        val windows = ChorusWindows.list(features, sheet(*starts))
        assertTrue(windows.all { it.followsLyrics && it.start in starts.toList() && it.length in 11f..62f })
        assertTrue(windows.any { it.start == 4f && it.end == 16f && it.endLine == 4 })
    }

    @Test
    fun longPauseAllowsTheWindowToEndBeforeTheNextLine() {
        val ends = ChorusWindows.list(features, sheet(0f, 4f, 8f, 12f, 32f, 36f)).filter { it.start == 0f && it.endLine == 4 }
        assertEquals(listOf(18.4f, 21f), ends.map(ChorusWindow::end))
    }

    @Test
    fun windowsNeverRunPastTheEndOfTheSong() {
        val windows = ChorusWindows.list(features, sheet(0f, 6f, 12f, 18f, 24f, 38f))
        assertTrue(windows.isNotEmpty())
        assertTrue(windows.all { it.end <= features.durationSeconds + 1f })
    }

    @Test
    fun withoutLyricsWindowsSlideAcrossTheWholeSong() {
        val windows = ChorusWindows.list(features, null)
        assertFalse(windows.any(ChorusWindow::followsLyrics))
        assertEquals(0f, windows.first().start, 0f)
        assertTrue(windows.all { it.end <= features.durationSeconds && it.length * 2 <= features.durationSeconds + 1f })
    }

    /** 歌词全挤在开头几秒，曾经一个窗口都列不出来，整首歌因此没有高潮。 */
    @Test
    fun lyricsCrammedTogetherFallBackToSlidingWindows() {
        val windows = ChorusWindows.list(features, sheet(0f, 0.2f, 0.5f, 0.9f, 1f, 1.2f, 1.3f, 1.5f))
        assertTrue(windows.isNotEmpty())
        assertFalse(windows.any(ChorusWindow::followsLyrics))
    }

    @Test
    fun overlapIsTheSharedPartOfBothSpans() {
        val window = ChorusWindow(10f, 30f)
        assertEquals(1f, window.overlap(10f, 30f), 0f)
        assertEquals(1f / 3f, window.overlap(20f, 40f), 1e-6f)
        assertEquals(0f, window.overlap(40f, 50f), 0f)
    }
}
