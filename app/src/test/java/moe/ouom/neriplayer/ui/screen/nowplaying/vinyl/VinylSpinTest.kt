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
        assertEquals("it is in the middle again", 0f, spin.angleBeside("a"), 0f)
    }

    /** 连着切歌时前面几张都还在滑出去，每一张都停在自己的角度 */
    @Test
    fun skippingAgainDoesNotTurnTheRecordsStillOnTheirWayOut() {
        play(5f)
        val first = spin.angle
        spin.turnTo("b")
        play(3f)
        val second = spin.angle
        spin.turnTo("c")
        assertEquals(first, spin.angleBeside("a"), 0f)
        assertEquals(second, spin.angleBeside("b"), 0f)
        play(2f)
        val third = spin.angle
        spin.turnTo("a")
        assertEquals("caught again before it was gone", first, spin.angle, 0f)
        assertEquals(second, spin.angleBeside("b"), 0f)
        assertEquals(third, spin.angleBeside("c"), 0f)
    }

    @Test
    fun aRecordLongGoneStartsAgain() {
        play(5f)
        val first = spin.angle
        listOf("b", "c", "d", "e", "f", "g").forEach(spin::turnTo)
        assertEquals(first, spin.angleBeside("a"), 0f)
        spin.turnTo("h")
        assertEquals("nothing is kept for ever", 0f, spin.angleBeside("a"), 0f)
    }

    /** 标签滚动时经过半圈，也要一直朝同一边转 */
    @Test
    fun theCoverFliesAwayAtTheAngleThatWasSeenWithoutTurningTheOtherWay() {
        while (spin.angle < 170f) spin.advance(0.016f, turning = true)
        val angle = spin.angle
        assertEquals("at rest", angle, spin.flightTurn(0f), 0.001f)
        assertEquals("still sliding", angle + 35f, spin.flightTurn(35f), 0.001f)
        while (spin.angle < 200f) spin.advance(0.016f, turning = true)
        assertEquals("the short way back", spin.angle - 360f, spin.flightTurn(0f), 0.001f)
        assertEquals(spin.angle - 360f - 35f, spin.flightTurn(-35f), 0.001f)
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
