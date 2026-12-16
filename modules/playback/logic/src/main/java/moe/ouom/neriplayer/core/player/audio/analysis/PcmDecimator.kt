package moe.ouom.neriplayer.core.player.audio.analysis

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 整数倍抽取，把解码输出降到 22 kHz 附近。
 *
 * 频率映射都用 [outputRate] 计算，因此 44.1k 与 48k 系列不需要互相重采样。
 */
internal class PcmDecimator(inputRate: Int) {
    val factor: Int = (inputRate.toDouble() / TARGET_RATE).roundToInt().coerceAtLeast(1)
    val outputRate: Float = inputRate.toFloat() / factor

    private val taps = if (factor == 1) floatArrayOf(1f) else lowPassTaps(factor)
    private val history = FloatArray(taps.size)
    private var cursor = 0
    private var phase = 0

    /** 推入一个样本；每 [factor] 个样本产出一个值，其余时刻返回 NaN。 */
    fun push(sample: Float): Float {
        history[cursor] = sample
        cursor = if (cursor + 1 == history.size) 0 else cursor + 1
        phase++
        if (phase < factor) return Float.NaN
        phase = 0
        var sum = 0f
        var position = cursor
        for (tap in taps) {
            sum += history[position] * tap
            position = if (position + 1 == history.size) 0 else position + 1
        }
        return sum
    }

    private companion object {
        const val TARGET_RATE = 22_050.0
        const val TAPS_PER_PHASE = 12

        fun lowPassTaps(factor: Int): FloatArray {
            val count = factor * TAPS_PER_PHASE + 1
            val center = (count - 1) / 2.0
            val cutoff = 0.44 / factor
            val raw = DoubleArray(count) { index ->
                val x = index - center
                val sinc = if (x == 0.0) 2 * cutoff else sin(2 * PI * cutoff * x) / (PI * x)
                val ratio = index.toDouble() / (count - 1)
                sinc * (0.42 - 0.5 * cos(2 * PI * ratio) + 0.08 * cos(4 * PI * ratio))
            }
            val gain = raw.sum()
            return FloatArray(count) { (raw[it] / gain).toFloat() }
        }
    }
}
