package moe.ouom.neriplayer.platform.recognition.clip

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RecognitionClipTest {

    @Test
    fun `a slice stops at the end of the recording`() {
        val clip = RecognitionClip(FloatArray(40) { it.toFloat() }, sampleRate = 10)

        assertEquals(4.0, clip.seconds, 0.0)
        assertArrayEquals(floatArrayOf(10f, 11f, 12f, 13f, 14f), clip.slice(1.0, 0.5).samples, 0f)
        assertEquals(1.0, clip.slice(3.0, 5.0).seconds, 0.0)
        assertEquals(0.0, clip.slice(9.0, 5.0).seconds, 0.0)
    }

    @Test
    fun `an unknown sample rate is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { RecognitionClip(FloatArray(4), sampleRate = 0) }
    }

    @Test
    fun `the same rate returns the recording untouched`() {
        val samples = FloatArray(8) { it.toFloat() }

        assertSame(samples, RecognitionClip(samples, 8_000).resampledTo(8_000))
    }

    @Test
    fun `audible tones keep their level and position at every recording rate`() {
        for (rate in listOf(16_000, 22_050, 32_000, 44_100, 48_000, 96_000)) {
            val low = RecognitionClip(tone(1_000.0, rate), rate).resampledTo(8_000)
            assertEquals("length at $rate", 8_000, low.size)
            for (index in 200 until 7_800) {
                val expected = 0.5 * sin(2 * PI * 1_000.0 * index / 8_000)
                assertEquals("sample $index at $rate", expected, low[index].toDouble(), 0.002)
            }
        }
    }

    @Test
    fun `tones above the new range disappear instead of folding back`() {
        val folded = RecognitionClip(tone(6_000.0, 48_000), 48_000).resampledTo(8_000)

        // 隔点抽取的话，6 kHz 会原样变成 2 kHz
        assertTrue("left over: ${level(folded)}", level(folded) < 0.001)
    }

    @Test
    fun `a slower recording can be brought up to the wanted rate`() {
        val raised = RecognitionClip(tone(440.0, 6_000), 6_000).resampledTo(8_000)

        assertEquals(8_000, raised.size)
        assertTrue((200 until 7_800).all { abs(raised[it] - 0.5 * sin(2 * PI * 440.0 * it / 8_000)) < 0.002 })
    }

    private fun tone(frequency: Double, rate: Int) =
        FloatArray(rate) { (0.5 * sin(2 * PI * frequency * it / rate)).toFloat() }

    private fun level(samples: FloatArray): Double {
        val middle = samples.copyOfRange(200, samples.size - 200)
        return sqrt(middle.sumOf { it.toDouble() * it } / middle.size)
    }
}
