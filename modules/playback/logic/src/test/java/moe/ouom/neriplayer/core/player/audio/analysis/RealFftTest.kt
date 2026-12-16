package moe.ouom.neriplayer.core.player.audio.analysis

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RealFftTest {
    @Test
    fun matchesDirectTransform() {
        val size = 64
        val input = FloatArray(size) { sin(it * 0.7f) + 0.3f * cos(it * 1.9f) }
        val output = FloatArray(size / 2 + 1)
        RealFft(size).powerSpectrum(input, 0, output)
        val window = FloatArray(size) { 0.5f - 0.5f * cos(2 * PI * it / size).toFloat() }
        val expected = FloatArray(size / 2 + 1) { bin ->
            var real = 0.0
            var imaginary = 0.0
            for (index in 0 until size) {
                val angle = 2 * PI * bin * index / size
                real += input[index] * window[index] * cos(angle)
                imaginary -= input[index] * window[index] * sin(angle)
            }
            (real * real + imaginary * imaginary).toFloat()
        }
        // 只比较形状，归一化常数由实现决定
        val scale = output.max() / expected.max()
        for (bin in expected.indices) assertEquals("bin $bin", expected[bin] * scale, output[bin], output.max() * 2e-2f)
    }

    @Test
    fun lengthMustBeAPowerOfTwo() {
        listOf(4, 48, 63).forEach { size -> assertThrows(IllegalArgumentException::class.java) { RealFft(size) } }
    }

    @Test
    fun decimatorKeepsLowTonesAndRejectsAliases() {
        fun level(frequency: Double): Double {
            val decimator = PcmDecimator(44_100)
            var energy = 0.0
            var count = 0
            for (index in 0 until 44_100) {
                val value = decimator.push(sin(2 * PI * frequency * index / 44_100).toFloat())
                if (!value.isNaN() && index > 4_410) { energy += value * value; count++ }
            }
            return energy / count
        }
        assertTrue(level(440.0) > 0.4)
        assertTrue("高频混叠未滤除", level(18_000.0) < 0.005)
    }
}
