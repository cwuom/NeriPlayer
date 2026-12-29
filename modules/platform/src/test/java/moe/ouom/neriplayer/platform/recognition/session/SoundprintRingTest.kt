package moe.ouom.neriplayer.platform.recognition.session

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundprintRingTest {
    private val ring = SoundprintRing()
    private val half = Soundprint(FloatArray(45) { if (it % 2 == 0) 0.8f else 0.3f }, now = 0.8f)

    @Test
    fun `an idle ring is a row of dots with one slow light`() {
        run(seconds = 2f, RecognitionPhase.IDLE)
        assertTrue(bars { ring.heightAt(it) }.all { it < 0.001f })
        val before = brightest()
        run(seconds = 1f, RecognitionPhase.IDLE)
        assertEquals("一秒走十四格", 14f, (brightest() - before).mod(SOUNDPRINT_BARS).toFloat(), 2f)
    }

    @Test
    fun `waiting is brighter and faster than resting`() {
        run(seconds = 3f, RecognitionPhase.IDLE)
        val resting = bars { ring.lightAt(it) }.max()
        run(seconds = 3f, RecognitionPhase.WAITING)
        assertTrue(bars { ring.lightAt(it) }.max() > resting + 0.1f)
        val before = brightest()
        run(seconds = 0.5f, RecognitionPhase.WAITING)
        assertEquals(35f, (brightest() - before).mod(SOUNDPRINT_BARS).toFloat(), 3f)
    }

    @Test
    fun `the ring is filled as far as the sound was heard`() {
        run(seconds = 1f, RecognitionPhase.LISTENING, half)
        assertTrue(ring.heightAt(0) > ring.heightAt(1))
        assertTrue((0 until 45).all { ring.heightAt(it) > 0.1f })
        assertTrue((50 until SOUNDPRINT_BARS).all { ring.heightAt(it) < 0.01f && ring.lightAt(it) < 0.25f })
        assertTrue(ring.pulse > 0.9f)
    }

    @Test
    fun `everything sinks back after stopping`() {
        run(seconds = 1f, RecognitionPhase.LISTENING, half)
        run(seconds = 2f, RecognitionPhase.IDLE)
        assertTrue(bars { ring.heightAt(it) }.all { it < 0.001f })
        assertEquals(0f, ring.pulse, 0.001f)
    }

    @Test
    fun `while matching the recorded shape stays and a crest runs over it`() {
        val whole = Soundprint(FloatArray(SOUNDPRINT_BARS) { 0.5f + 0.4f * (it % 3) }, now = 0f)
        run(seconds = 2f, RecognitionPhase.MATCHING, whole)
        val first = bars { ring.heightAt(it) }
        run(seconds = 0.4f, RecognitionPhase.MATCHING, whole)
        val later = bars { ring.heightAt(it) }
        assertTrue(first.zip(later).any { (a, b) -> abs(a - b) > 0.2f })
        assertTrue(later.all { it > 0.02f })
    }

    @Test
    fun `the speed does not depend on the frame rate and a hiccup does not jump`() {
        val other = SoundprintRing()
        repeat(60) { ring.advance(1f / 60, RecognitionPhase.LISTENING, half) }
        repeat(120) { other.advance(1f / 120, RecognitionPhase.LISTENING, half) }
        for (bar in 0 until SOUNDPRINT_BARS) assertEquals(ring.heightAt(bar), other.heightAt(bar), 0.01f)

        val before = brightest()
        ring.advance(seconds = 3f, RecognitionPhase.IDLE, Soundprint.Empty)
        assertTrue((brightest() - before).mod(SOUNDPRINT_BARS) <= 46)
        assertTrue("卡了一下之后还要慢慢落", ring.heightAt(0) > 0.5f)
    }

    private fun run(seconds: Float, phase: RecognitionPhase, sound: Soundprint = Soundprint.Empty) =
        repeat((seconds * 60).toInt()) { ring.advance(1f / 60, phase, sound) }

    private fun bars(value: (Int) -> Float): List<Float> = (0 until SOUNDPRINT_BARS).map(value)

    private fun brightest(): Int = (0 until SOUNDPRINT_BARS).maxBy(ring::lightAt)
}
