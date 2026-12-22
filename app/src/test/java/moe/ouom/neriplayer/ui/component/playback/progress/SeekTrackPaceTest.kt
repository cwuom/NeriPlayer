package moe.ouom.neriplayer.ui.component.playback.progress

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SeekTrackPaceTest {
    private val pace = SeekTrackPace()

    @Test
    fun `an ordinary song rests between steps of a quarter pixel`() {
        pace.onDraw(widthPx = 1_000f, moving = false)
        assertEquals(60L, pace.restMs(durationMs = 240_000L, playbackSpeed = 1f))
        assertEquals(30L, pace.restMs(durationMs = 240_000L, playbackSpeed = 2f))
    }

    @Test
    fun `long recordings still refresh a few times a second`() {
        pace.onDraw(widthPx = 1_000f, moving = false)
        assertEquals(250L, pace.restMs(durationMs = 6 * 3_600_000L, playbackSpeed = 1f))
    }

    @Test
    fun `short clips on wide tracks keep drawing every frame`() {
        pace.onDraw(widthPx = 2_000f, moving = false)
        assertTrue(pace.restMs(durationMs = 10_000L, playbackSpeed = 1f) <= 1L)
    }

    @Test
    fun `a moving outline and unusable values never pause drawing`() {
        assertEquals("还没画过", 0L, pace.restMs(240_000L, 1f))
        pace.onDraw(widthPx = 1_000f, moving = true)
        assertEquals(0L, pace.restMs(240_000L, 1f))
        pace.onDraw(widthPx = 1_000f, moving = false)
        assertEquals(0L, pace.restMs(0L, 1f))
        assertEquals(0L, pace.restMs(240_000L, 0f))
        assertEquals(0L, pace.restMs(240_000L, Float.NaN))
    }
}
