package moe.ouom.neriplayer.core.player.spatial.calibration

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_BANDS

/** 校准放的声音：频率从低滑到高。反算出来的是这条路上每个频率各有多响 */
internal object CalibrationSweep {
    const val RATE = 48_000

    /** 一段放多久，和两段开头隔多久；中间空出来等蓝牙和房间的尾巴 */
    const val LENGTH = RATE
    const val SLOT = RATE * 5 / 4
    private const val LOW = 150.0
    private const val HIGH = 20_000.0
    private const val FADE = RATE / 100

    /** 一段刚放到第几分之几时的频率 */
    fun frequencyAt(part: Float): Double = LOW * (HIGH / LOW).pow(part.coerceIn(0f, 1f).toDouble())

    fun sound(level: Float): FloatArray = slide(LENGTH, LOW, HIGH, level)

    /** [length] 帧里从 [low] 滑到 [high]，越高滑得越快 */
    fun slide(length: Int, low: Double, high: Double, level: Float): FloatArray {
        val rise = ln(high / low)
        val seconds = length.toDouble() / RATE
        return FloatArray(length) { i ->
            val phase = 2 * PI * low * seconds / rise * (exp(i.toDouble() / length * rise) - 1)
            val edge = min(1.0, min(i, length - 1 - i).toDouble() / FADE)
            (level * edge * sin(phase)).toFloat()
        }
    }

    /** 从 [recorded] 的第 [from] 帧起取 [length] 帧，除掉放出去的声音，剩下的就是这条路的响应；第 n 个是晚 n 帧到的 */
    fun response(recorded: FloatArray, from: Int, length: Int, sweep: FloatArray): DoubleArray {
        var size = 1
        while (size < length + sweep.size) size *= 2
        val heard = Spectrum(size)
        val played = Spectrum(size)
        for (at in maxOf(from, 0) until min(from + length, recorded.size)) heard.re[at - from] = recorded[at].toDouble()
        for (i in sweep.indices) played.re[i] = sweep[i].toDouble()
        heard.transform(backwards = false)
        played.transform(backwards = false)
        val loudest = played.loudest()
        for (i in 0 until size) {
            // 没放过的频率里只有杂音，不能跟着放大
            val power = played.power(i) + loudest * QUIET
            val re = (heard.re[i] * played.re[i] + heard.im[i] * played.im[i]) / power
            heard.im[i] = (heard.im[i] * played.re[i] - heard.re[i] * played.im[i]) / power
            heard.re[i] = re
        }
        heard.transform(backwards = true)
        return heard.re.copyOf(length)
    }

    private const val QUIET = 1e-4
}

/** 分的频段和核心库一样：200 Hz 以下 8 段，往上按耳朵的分辨率 96 段 */
internal object CalibrationBands {
    private const val LOW_BANDS = 8
    private const val SIZE = 32_768
    private const val FADE = 48

    private val edges: DoubleArray = run {
        val from = erb(200.0)
        val to = erb(16_000.0)
        DoubleArray(HEADPHONE_BANDS + 1) { i ->
            if (i < LOW_BANDS) 20 + 22.5 * i
            else (10.0.pow((from + (to - from) * (i - LOW_BANDS) / (HEADPHONE_BANDS - LOW_BANDS)) / 21.4) - 1) / 0.00437
        }
    }

    private fun erb(hz: Double) = 21.4 * log10(1 + 0.00437 * hz)

    fun middle(band: Int): Double = (edges[band] + edges[band + 1]) / 2

    /** [response] 从 [from] 起 [count] 个，每段频率里有多少能量 */
    fun energies(response: DoubleArray, from: Int, count: Int): DoubleArray {
        val spectrum = Spectrum(SIZE)
        for (i in 0 until count) {
            if (from + i in response.indices) spectrum.re[i] = response[from + i] * min(1.0, min(i, count - 1 - i).toDouble() / FADE)
        }
        spectrum.transform(backwards = false)
        return DoubleArray(HEADPHONE_BANDS) { band ->
            val first = ceil(edges[band] * SIZE / CalibrationSweep.RATE).toInt()
            val until = ceil(edges[band + 1] * SIZE / CalibrationSweep.RATE).toInt()
            (first until until).sumOf { spectrum.power(it) }
        }
    }
}

/** 长度是 2 的整数次方的傅里叶变换 */
internal class Spectrum(private val size: Int) {
    val re = DoubleArray(size)
    val im = DoubleArray(size)

    fun power(at: Int): Double = re[at] * re[at] + im[at] * im[at]

    fun loudest(): Double = re.indices.maxOf(::power)

    fun transform(backwards: Boolean) {
        reorder()
        var span = 2
        while (span <= size) {
            butterflies(span, if (backwards) 2 * PI / span else -2 * PI / span)
            span *= 2
        }
        if (!backwards) return
        for (i in 0 until size) {
            re[i] /= size.toDouble()
            im[i] /= size.toDouble()
        }
    }

    private fun reorder() {
        val shift = 32 - size.countTrailingZeroBits()
        for (i in 0 until size) {
            val other = Integer.reverse(i) ushr shift
            if (other > i) {
                re[i] = re[other].also { re[other] = re[i] }
                im[i] = im[other].also { im[other] = im[i] }
            }
        }
    }

    private fun butterflies(span: Int, angle: Double) {
        val half = span / 2
        val turnRe = DoubleArray(half) { cos(angle * it) }
        val turnIm = DoubleArray(half) { sin(angle * it) }
        var start = 0
        while (start < size) {
            for (k in 0 until half) turn(start + k, start + k + half, turnRe[k], turnIm[k])
            start += span
        }
    }

    private fun turn(a: Int, b: Int, turnRe: Double, turnIm: Double) {
        val x = re[b] * turnRe - im[b] * turnIm
        val y = re[b] * turnIm + im[b] * turnRe
        re[b] = re[a] - x
        im[b] = im[a] - y
        re[a] += x
        im[a] += y
    }
}

/** 最响的那一点，只在 [from] 到 [until] 之间找 */
internal fun DoubleArray.peak(from: Int, until: Int): Int = (maxOf(0, from) until min(until, size)).maxBy { abs(this[it]) }

internal fun decibels(power: Double): Double = 10 * log10(maxOf(power, 1e-30))
