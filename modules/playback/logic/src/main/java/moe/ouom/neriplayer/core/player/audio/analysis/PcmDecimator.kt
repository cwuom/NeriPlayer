package moe.ouom.neriplayer.core.player.audio.analysis

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 把解码输出降到 22 或 24 kHz，逐级减半。
 *
 * 频率映射都用 [outputRate] 计算，因此 44.1k 与 48k 系列不需要互相重采样。
 */
internal class PcmDecimator(inputRate: Int) {
    private val stages = stagesFor(inputRate)
    val outputRate: Float = inputRate.toFloat() / (1 shl stages.size)

    /** 就地处理 [samples] 的前 [count] 个样本，返回剩下的个数；单次不得超过 [MAX_BLOCK]。 */
    fun process(samples: FloatArray, count: Int): Int = stages.fold(count) { left, stage -> stage.halve(samples, left) }

    companion object {
        const val MAX_BLOCK = 4_096
        private const val LOWEST_RATE = 20_000

        private fun stagesFor(inputRate: Int): List<HalvingFilter> {
            val count = generateSequence(inputRate / 2) { it / 2 }.takeWhile { it >= LOWEST_RATE }.count()
            return List(count) { index -> if (index == count - 1) SteepHalving() else GentleHalving() }
        }
    }
}

/** 对称低通加二抽一，窗口长 [taps]；跨块的样本由 [line] 衔接。 */
private abstract class HalvingFilter(private val taps: Int) {
    /** 上一块末尾的 taps - 1 个样本在前，新样本接在后面 */
    protected val line = FloatArray(taps - 1 + PcmDecimator.MAX_BLOCK)
    private var phase = 1

    /** 以 line[start] 为首样本的那个窗口的滤波结果 */
    protected abstract fun filterAt(start: Int): Float

    fun halve(samples: FloatArray, count: Int): Int {
        samples.copyInto(line, taps - 1, 0, count)
        var written = 0
        var start = phase
        while (start < count) {
            samples[written++] = filterAt(start)
            start += 2
        }
        phase = start - count
        line.copyInto(line, 0, count, count + taps - 1)
        return written
    }
}

/** 最后一级要在保留频段边缘陡降；系数左右相同，先加后乘省下一半乘法。 */
private class SteepHalving : HalvingFilter(TAPS) {
    private val half = lowPass()

    override fun filterAt(start: Int): Float {
        val line = line
        val half = half
        var low = start
        var high = start + TAPS - 1
        var sum = line[start + CENTER] * half[CENTER]
        for (index in 0 until CENTER) sum += (line[low++] + line[high--]) * half[index]
        return sum
    }

    private companion object {
        const val TAPS = 25
        const val CENTER = TAPS / 2
        const val CUTOFF = 0.22

        fun lowPass(): FloatArray {
            val raw = DoubleArray(TAPS) { index ->
                val x = (index - CENTER).toDouble()
                val sinc = if (x == 0.0) 2 * CUTOFF else sin(2 * PI * CUTOFF * x) / (PI * x)
                val ratio = index.toDouble() / (TAPS - 1)
                sinc * (0.42 - 0.5 * cos(2 * PI * ratio) + 0.08 * cos(4 * PI * ratio))
            }
            val gain = raw.sum()
            return FloatArray(CENTER + 1) { (raw[it] / gain).toFloat() }
        }
    }
}

/**
 * 高采样率的前几级，要保留的频段离折返点还很远，用最平坦的 11 抽头半带滤波器即可。
 *
 * 半带滤波器除中心外每隔一个系数就是零，每个输出只要四次乘法。
 */
private class GentleHalving : HalvingFilter(11) {
    override fun filterAt(start: Int): Float {
        val line = line
        return line[start + 5] * 0.5f +
            (line[start + 4] + line[start + 6]) * (150f / 512f) -
            (line[start + 2] + line[start + 8]) * (25f / 512f) +
            (line[start] + line[start + 10]) * (3f / 512f)
    }
}
