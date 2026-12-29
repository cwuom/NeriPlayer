package moe.ouom.neriplayer.platform.recognition.session

import moe.ouom.neriplayer.platform.recognition.clip.RecognitionClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundprintTest {
    @Test
    fun `louder sound gives a higher level between nothing and everything`() {
        val levels = listOf(0f, 0.001f, 0.01f, 0.1f, 1f).map { volume -> loudness(FloatArray(64) { volume }, 0, 64) }
        assertEquals(0f, levels.first(), 0f)
        assertEquals(1f, levels.last(), 0f)
        assertTrue(levels.zipWithNext().all { (quiet, loud) -> quiet <= loud })
        assertEquals(0f, loudness(FloatArray(4) { 1f }, 2, 2), 0f)
    }

    @Test
    fun `far away music shows its beat as clearly as near music`() {
        val near = printOf(low = 0.05f, high = 0.5f)
        val far = printOf(low = 0.002f, high = 0.02f)
        for (bar in 0 until SOUNDPRINT_BARS) assertEquals(near.heightAt(bar), far.heightAt(bar), 0.01f)
        assertEquals(1f, near.heightAt(0), 0.001f)
    }

    @Test
    fun `steady noise is not drawn like singing`() {
        val print = printOf(low = 0.0100f, high = 0.0102f)
        assertTrue((0 until SOUNDPRINT_BARS).all { print.heightAt(it) < 0.2f })
    }

    @Test
    fun `the bars share a clip evenly and a tiny clip has none`() {
        assertEquals(SOUNDPRINT_BARS, soundprintOf(RecognitionClip(FloatArray(1_000) { 0.1f }, 100)).filled)
        assertEquals(0, soundprintOf(RecognitionClip(FloatArray(40) { 0.1f }, 100)).filled)
        assertEquals(1_000, 1_000.barStart(SOUNDPRINT_BARS))
        // 采样数乘上格数会超出 Int
        assertEquals(47_466_666, 48_000_000.barStart(SOUNDPRINT_BARS - 1))
    }

    /** 一格响一格轻，像鼓点 */
    private fun printOf(low: Float, high: Float): Soundprint {
        val perBar = 10
        val samples = FloatArray(SOUNDPRINT_BARS * perBar) { if (it / perBar % 2 == 0) high else low }
        return soundprintOf(RecognitionClip(samples, sampleRate = 60))
    }
}
