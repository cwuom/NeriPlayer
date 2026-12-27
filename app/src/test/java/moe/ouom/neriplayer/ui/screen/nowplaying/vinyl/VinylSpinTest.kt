package moe.ouom.neriplayer.ui.screen.nowplaying.vinyl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VinylSpinTest {
    private val spin = VinylSpin().apply { turnTo("a") }

    private fun play(seconds: Float, turning: Boolean = true) = repeat((seconds / 0.016f).toInt()) { spin.advance(0.016f, turning) }

    @Test
    fun itGetsUpToSpeedAndSlowsDownAgain() {
        play(0.2f)
        val early = spin.angle
        assertTrue("a soft start: $early", early > 0f && early < 0.2f * 18f / 2f)
        play(3f)
        val before = spin.angle
        play(1f)
        assertEquals("18 degrees a second", 18f, spin.angle - before, 0.5f)

        play(2f, turning = false)
        val stopped = spin.angle
        assertTrue("it rolls on for a moment", stopped > before + 18f)
        play(1f, turning = false)
        assertEquals(stopped, spin.angle, 0f)
    }

    @Test
    fun anotherSongIsAnotherRecord() {
        play(4f)
        val left = spin.angle
        spin.turnTo("b")
        assertEquals(0f, spin.angle, 0f)
        assertEquals("the old one leaves as it stood", left, spin.angleBeside("a"), 0f)
        assertEquals(0f, spin.angleBeside("c"), 0f)
        assertEquals(0f, spin.angleBeside(null), 0f)

        play(1f)
        val now = spin.angle
        spin.turnTo("b")
        assertEquals("the same song keeps turning", now, spin.angle, 0f)
    }

    @Test
    fun slidingBackShowsTheSameRecordAtTheSameAngle() {
        play(5f)
        val left = spin.angle
        spin.turnTo("b")
        play(3f)
        val second = spin.angle
        spin.turnTo("a")
        assertEquals(left, spin.angle, 0f)
        assertEquals(second, spin.angleBeside("b"), 0f)
        assertEquals("only the last one is remembered", 0f, spin.angleBeside("a"), 0f)
    }

    @Test
    fun itStandsStillAtOnceWhenTheCoverFliesAway() {
        play(3f)
        val before = spin.angle
        spin.halt()
        play(1f, turning = false)
        assertEquals(before, spin.angle, 0f)
    }

    @Test
    fun aLongPauseBetweenTwoFramesDoesNotJump() {
        play(3f)
        val before = spin.angle
        spin.advance(30f, turning = true)
        assertTrue(spin.angle - before < 1f)
    }
}
