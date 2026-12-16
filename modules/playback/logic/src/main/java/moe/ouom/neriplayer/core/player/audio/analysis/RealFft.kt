package moe.ouom.neriplayer.core.player.audio.analysis

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 定长实数 FFT，只输出功率谱。
 *
 * 把 N 点实数序列折叠成 N/2 点复数序列计算，再做一次蝶形还原，
 * 工作区在构造时一次分配，逐帧调用不产生垃圾。
 */
internal class RealFft(val size: Int) {
    private val half = size / 2
    private val re = FloatArray(half)
    private val im = FloatArray(half)
    private val window = FloatArray(size) { (0.5 - 0.5 * cos(2.0 * PI * it / size)).toFloat() }
    private val twiddleCos = FloatArray(half) { cos(2.0 * PI * it / size).toFloat() }
    private val twiddleSin = FloatArray(half) { sin(2.0 * PI * it / size).toFloat() }
    private val reversed = bitReversal(size)

    /** 加汉宁窗后写出 `size / 2 + 1` 个功率值，已按窗能量归一。 */
    fun powerSpectrum(input: FloatArray, offset: Int, output: FloatArray) {
        for (index in 0 until half) {
            val target = reversed[index]
            val source = offset + 2 * index
            re[target] = input[source] * window[2 * index]
            im[target] = input[source + 1] * window[2 * index + 1]
        }
        transform()
        val scale = 1f / (size.toFloat() * size * HANN_POWER)
        val dc = re[0] + im[0]
        val nyquist = re[0] - im[0]
        output[0] = dc * dc * scale
        output[half] = nyquist * nyquist * scale
        for (k in 1 until half) {
            val mirror = half - k
            val evenRe = (re[k] + re[mirror]) * 0.5f
            val evenIm = (im[k] - im[mirror]) * 0.5f
            val oddRe = (im[k] + im[mirror]) * 0.5f
            val oddIm = (re[mirror] - re[k]) * 0.5f
            val realPart = evenRe + oddRe * twiddleCos[k] + oddIm * twiddleSin[k]
            val imagPart = evenIm + oddIm * twiddleCos[k] - oddRe * twiddleSin[k]
            output[k] = 2f * (realPart * realPart + imagPart * imagPart) * scale
        }
    }

    private fun transform() {
        var span = 1
        while (span < half) {
            var group = 0
            while (group < half) {
                butterfly(group, span)
                group += span * 2
            }
            span *= 2
        }
    }

    private fun butterfly(group: Int, span: Int) {
        val step = half / span
        for (offset in 0 until span) {
            val cosine = twiddleCos[offset * step]
            val sine = twiddleSin[offset * step]
            val upper = group + offset
            val lower = upper + span
            val lowerRe = re[lower] * cosine + im[lower] * sine
            val lowerIm = im[lower] * cosine - re[lower] * sine
            re[lower] = re[upper] - lowerRe
            im[lower] = im[upper] - lowerIm
            re[upper] += lowerRe
            im[upper] += lowerIm
        }
    }

    private companion object {
        const val HANN_POWER = 0.375f

        fun bitReversal(size: Int): IntArray {
            require(size >= 8 && size.countOneBits() == 1) { "FFT 长度必须是不小于 8 的 2 的幂" }
            val shift = 33 - size.countTrailingZeroBits()
            return IntArray(size / 2) { Integer.reverse(it) ushr shift }
        }
    }
}
