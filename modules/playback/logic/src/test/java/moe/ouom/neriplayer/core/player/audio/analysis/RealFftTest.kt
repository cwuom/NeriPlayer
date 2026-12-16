package moe.ouom.neriplayer.core.player.audio.analysis

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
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
        fun level(rate: Int, frequency: Double): Double {
            val samples = FloatArray(PcmDecimator.MAX_BLOCK) { sin(2 * PI * frequency * it / rate).toFloat() }
            val kept = PcmDecimator(rate).process(samples, samples.size)
            return samples.slice(64 until kept).sumOf { (it * it).toDouble() } / (kept - 64)
        }
        for (rate in listOf(44_100, 48_000, 96_000, 192_000)) {
            assertEquals("$rate 低频应原样保留", 0.5, level(rate, 440.0), 0.02)
            for (image in listOf(16_000.0, 18_000.0, rate / 2 - 4_000.0)) {
                assertTrue("$rate $image 高频混叠未滤除", level(rate, image) < 0.005)
            }
        }
        // 高采样率多出来的前几级不能在保留频段里再削一刀
        for (rate in listOf(96_000, 192_000)) assertEquals("$rate", level(48_000, 9_000.0), level(rate, 9_000.0), 0.01)
    }

    @Test
    fun splittingTheInputDoesNotChangeTheResult() {
        val source = FloatArray(4_000) { sin(it * 0.05f) + 0.2f * cos(it * 0.9f) }
        val whole = source.copyOf()
        val expected = whole.copyOf(PcmDecimator(96_000).process(whole, whole.size))
        val decimator = PcmDecimator(96_000)
        val pieces = ArrayList<Float>()
        var start = 0
        for (length in listOf(1, 2, 3, 997, 1_500, 1_497)) {
            val block = source.copyOfRange(start, start + length)
            repeat(decimator.process(block, length)) { pieces += block[it] }
            start += length
        }
        assertArrayEquals(expected, pieces.toFloatArray(), 0f)
    }
}
