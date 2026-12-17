package moe.ouom.neriplayer.core.player.karaoke

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class KaraokeStftLayoutTest {
    private val light = KaraokeStftLayout()
    private val large = KaraokeStftLayout(fftSize = 2048, hop = 441, bins = 1024, frames = 512)

    @Test
    fun `48 kHz audio keeps the frequencies and the timing the model was trained on`() {
        for (trained in listOf(light, large)) {
            val scaled = trained.at(48_000)

            assertTrue(scaled.isUsable)
            assertEquals(trained.bins, scaled.bins)
            assertEquals(trained.frames, scaled.frames)
            assertTrue(difference(44_100.0 / trained.fftSize, 48_000.0 / scaled.fftSize) < 0.006)
            assertTrue(difference(trained.hop / 44_100.0, scaled.hop / 48_000.0) < 0.001)
        }
        assertEquals(2_240, large.at(48_000).fftSize)
        assertEquals(480, large.at(48_000).hop)
    }

    @Test
    fun `audio at the trained rate uses the layout as it is`() {
        assertSame(light, light.at(44_100))
        val other = light.copy(sampleRate = 48_000)
        assertSame(other, other.at(48_000))
    }

    @Test
    fun `only frame lengths the native transform supports are usable`() {
        assertTrue(light.isUsable)
        assertTrue(light.copy(fftSize = 4_480).isUsable)
        assertFalse(light.copy(fftSize = 4_458).isUsable)
        assertFalse(light.copy(fftSize = 5_120).isUsable)
    }

    private fun difference(expected: Double, actual: Double): Double = abs(actual / expected - 1.0)
}
