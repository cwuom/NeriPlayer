package moe.ouom.neriplayer.core.player.audio.live

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** 把功率谱按对数间隔收成 [count] 段，和耳朵对音高的感觉一致。边上只占一部分的频点按比例算 */
internal class SoundBands(val count: Int, private val lowest: Float, private val highest: Float, rate: Int, fftSize: Int) {
    private val edges = FloatArray(count + 1) { frequencyAt(it.toFloat()) * fftSize / rate + 0.5f }

    /** 第几段的位置换成频率，[index] 可以是小数 */
    fun frequencyAt(index: Float): Float = lowest * (highest / lowest).pow(index / count)

    fun collect(power: FloatArray, into: FloatArray) {
        for (band in 0 until count) into[band] = between(power, edges[band], edges[band + 1])
    }

    private fun between(power: FloatArray, from: Float, to: Float): Float {
        var sum = 0f
        var bin = floor(from).toInt()
        val end = minOf(ceil(to).toInt(), power.size)
        while (bin < end) {
            val share = minOf(to, bin + 1f) - maxOf(from, bin.toFloat())
            sum += power[bin] * share
            bin++
        }
        return sum
    }

    companion object {
        const val LOWEST_HZ = 40f
        const val HIGHEST_HZ = 16_000f

        /** 采样率不够高时，最高只到它能表示的地方 */
        fun highestFor(rate: Int): Float = minOf(HIGHEST_HZ, rate * 0.45f)

        /** 从这么轻到满幅对应 0 到 1，再轻就当作没有声音 */
        private const val RANGE_DB = 60f
        private const val FULL_DB = -6f

        /** 功率换成 0 到 1，按分贝均匀 */
        fun loudness(power: Float): Float {
            if (power < 1e-9f) return 0f
            return ((10f * log10(power) - FULL_DB) / RANGE_DB + 1f).coerceIn(0f, 1f)
        }
    }
}
