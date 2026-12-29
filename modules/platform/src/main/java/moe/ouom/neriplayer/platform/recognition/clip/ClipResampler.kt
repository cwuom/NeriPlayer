package moe.ouom.neriplayer.platform.recognition.clip

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** 滤波器每侧跨过这么多个过零点，再长对识别没有帮助 */
private const val ZERO_CROSSINGS = 16

/** 过渡带留在奈奎斯特频率以内，高频不会折回来变成假的频谱峰 */
private const val PASSBAND = 0.94

/**
 * 把录音换算到指纹要的采样率。
 *
 * 直接隔点抽取会让 4 kHz 以上的镲片和齿音折叠到指纹看的频段里，所以先低通再取点。
 * 两个采样率约分后，输出点落在有限个相位上，系数按相位算好就能反复用。
 */
internal class ClipResampler(from: Int, to: Int) {
    private val divisor = gcd(from, to)
    private val phases = to / divisor
    private val stride = from / divisor
    private val cutoff = min(1.0, to.toDouble() / from) * PASSBAND
    private val reach = ceil(ZERO_CROSSINGS / cutoff).toInt()
    private val taps = Array(phases, ::phaseTaps)

    fun resample(samples: FloatArray): FloatArray {
        val count = (samples.size.toLong() * phases / stride).toInt()
        return FloatArray(count) { index ->
            val position = index.toLong() * stride
            filter(samples, (position / phases).toInt(), taps[(position % phases).toInt()])
        }
    }

    private fun filter(samples: FloatArray, center: Int, taps: FloatArray): Float {
        val first = center - reach + 1
        var sum = 0f
        for (index in maxOf(0, -first) until minOf(taps.size, samples.size - first)) {
            sum += samples[first + index] * taps[index]
        }
        return sum
    }

    /** 每个相位的系数加起来都是 1，不同相位之间音量才不会起伏 */
    private fun phaseTaps(phase: Int): FloatArray {
        val offset = phase.toDouble() / phases
        val raw = DoubleArray(reach * 2) { index -> windowedSinc(index - reach + 1 - offset) }
        val sum = raw.sum()
        return FloatArray(raw.size) { (raw[it] / sum).toFloat() }
    }

    private fun windowedSinc(distance: Double): Double {
        val angle = PI * distance * cutoff
        val sinc = if (distance == 0.0) 1.0 else sin(angle) / angle
        val window = cos(PI * distance / (2 * reach))
        return sinc * window * window
    }

    private companion object {
        tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
    }
}
