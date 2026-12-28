package moe.ouom.neriplayer.core.player.lyrics.floating

import org.junit.Assert.assertEquals
import org.junit.Test

class LyricClockTest {
    @Test
    fun `it keeps running between two reports`() {
        val clock = LyricClock().next(10_000L, playing = true, speed = 1f, elapsedMs = 500L)

        assertEquals(10_000L, clock.positionAt(500L))
        assertEquals(11_200L, clock.positionAt(1_700L))
    }

    @Test
    fun `playback speed changes how fast it runs`() {
        val clock = LyricClock().next(10_000L, playing = true, speed = 1.5f, elapsedMs = 500L)

        assertEquals(11_500L, clock.positionAt(1_500L))
        assertEquals(1f, LyricClock().next(0L, playing = true, speed = Float.NaN, elapsedMs = 1L).speed)
        assertEquals(1f, LyricClock().next(0L, playing = true, speed = 0f, elapsedMs = 1L).speed)
    }

    @Test
    fun `pausing with an old report does not jump back and resuming does not jump ahead`() {
        val playing = LyricClock().next(10_000L, playing = true, speed = 1f, elapsedMs = 500L)
        val paused = playing.next(10_000L, playing = false, speed = 1f, elapsedMs = 2_500L)
        assertEquals(12_000L, paused.positionAt(60_000L))

        val resumed = paused.next(10_000L, playing = true, speed = 1f, elapsedMs = 60_000L)
        assertEquals(12_100L, resumed.positionAt(60_100L))
    }

    @Test
    fun `a seek moves it at once`() {
        val playing = LyricClock().next(10_000L, playing = true, speed = 1f, elapsedMs = 500L)

        assertEquals(90_000L, playing.next(90_000L, playing = true, speed = 1f, elapsedMs = 900L).positionAt(900L))
        assertEquals(1_000L, playing.next(1_000L, playing = true, speed = 1f, elapsedMs = 900L).positionAt(900L))
    }

    @Test
    fun `seeking to the last reported position restarts from there`() {
        val playing = LyricClock().next(10_000L, playing = true, speed = 1f, elapsedMs = 500L)
        val paused = playing.next(10_000L, playing = false, speed = 1f, elapsedMs = 4_500L)
        val sought = paused.seekTo(10_000L, elapsedMs = 9_000L)
        assertEquals(10_000L, sought.positionAt(60_000L))

        val resumed = sought.next(10_000L, playing = true, speed = 1f, elapsedMs = 60_000L)
        assertEquals(10_200L, resumed.positionAt(60_200L))
        assertEquals(10_300L, playing.seekTo(10_000L, elapsedMs = 4_500L).positionAt(4_800L))
    }
}
