package moe.ouom.neriplayer.core.player.spatial.calibration

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 找麦克风时一直响的沙沙声：很短的一段，一遍一遍地重复，左右两只耳机的不一样
 *
 * 每一遍都相同，录音里和前一遍对得上的就是耳机放的，对不上的是周围的杂音。不用管蓝牙晚多久，耳机挪到哪里马上就听得出来
 */
internal object FindingSound {
    /** 一遍约 85 毫秒 */
    const val PERIOD = 4_096
    private const val LOUDEST = 0.3
    private const val LOW = 800
    private const val HIGH = 10_000

    val left = murmur(seed = 1)
    val right = murmur(seed = 2)

    private fun murmur(seed: Long): FloatArray {
        val noise = softNoise(PERIOD, binAt(LOW)..binAt(HIGH), seed)
        val most = noise.peak()
        return FloatArray(PERIOD) { (noise[it] / most * LOUDEST).toFloat() }
    }

    fun binAt(hertz: Int): Int = hertz * PERIOD / CalibrationSweep.RATE
}

/** 首尾接得上的一段沙沙声：只有 [bins] 这些频率，起点是打乱的；每个八度一样响，越高越轻，不刺耳 */
internal fun softNoise(period: Int, bins: IntRange, seed: Long): DoubleArray {
    val random = Random(seed)
    val spectrum = Spectrum(period)
    for (bin in bins) {
        val turn = 2 * PI * random.nextDouble()
        val loud = 1 / sqrt(bin.toDouble())
        spectrum.re[bin] = loud * cos(turn)
        spectrum.im[bin] = loud * sin(turn)
        spectrum.re[period - bin] = spectrum.re[bin]
        spectrum.im[period - bin] = -spectrum.im[bin]
    }
    spectrum.transform(backwards = true)
    return spectrum.re
}

private fun DoubleArray.peak(): Double = maxOf(::abs)

/** 沙沙声一直放到没人听为止，开头慢慢响起来 */
internal class FindingScore : LiveSound(spatial = false) {
    override fun write(out: ShortArray, from: Int, until: Int) {
        for (frame in maxOf(from, 0) until until) {
            val loud = min(1f, frame.toFloat() / FADE) * Short.MAX_VALUE
            out[(frame - from) * width] = (FindingSound.left[frame % FindingSound.PERIOD] * loud).toInt().toShort()
            out[(frame - from) * width + 1] = (FindingSound.right[frame % FindingSound.PERIOD] * loud).toInt().toShort()
        }
    }

    private companion object {
        const val FADE = CalibrationSweep.RATE / 5
    }
}

/**
 * 这一刻录到的，只算耳机放的那一份
 *
 * @param level 各频段平均有多少分贝
 * @param ours 录到的里面有几成是耳机放的
 * @param noise 不是耳机放的那一份，各频段平均有多少分贝
 */
internal class Nearness(val level: Double, val ours: Double, val noise: Double) {
    /** 只有周围的声音时不到一成 */
    val heard: Boolean get() = ours >= 0.25
}

/**
 * 听录音里最近的两遍
 *
 * 不拿原来的声音去对：耳机和手机的快慢差一点点，一遍里错开几帧，高音就对不上了；相邻两遍错开得一样多，不受影响
 */
internal object FindingEar {
    /** 听一次要用到这么多帧 */
    const val NEEDED = 2 * FindingSound.PERIOD

    /** 两遍之间最多错开这么多帧 */
    private const val SLIP = 16
    private const val CLEARLY = 1.5

    /** 再听不清也当作有这么多是耳机的，免得一瞬间听不到时响度一下掉到底 */
    private const val LEAST_SHARE = 0.05

    /** 首尾淡掉以后，补回少掉的能量 */
    private const val LOUDER = 1.633

    private val bands: List<IntRange> = listOf(1_000, 1_400, 2_000, 2_800, 4_000, 5_600, 8_000).map(FindingSound::binAt).zipWithNext { from, until -> from until until }
    private val whole = bands.first().first..bands.last().last

    /** [samples] 到第 [until] 帧为止的两遍 */
    fun hear(samples: FloatArray, until: Int): Nearness {
        val now = spectrumOf(samples, until - FindingSound.PERIOD, window)
        val before = spectrumOf(samples, until - NEEDED, window)
        val match = match(now, before)
        val slip = slipOf(match)
        // 取中间那个：啸叫只占一两个频率，再响也不算数；对不上的有正有负，也就没有了
        val shares = bands.map { band ->
            val all = band.middle { (now.power(it) + before.power(it)) / 2 }
            if (all == 0.0) 0.0 else (band.middle { same(now, before, it, slip) } / all).coerceIn(0.0, 1.0)
        }
        // 多响只看最近的一遍，滑得快时才不会慢半拍
        val levels = bands.map { band -> decibels(band.middle(now::power)) }
        return Nearness(levels.part { shares[it] }, shares.average(), levels.part { 1 - shares[it] })
    }

    private fun List<Double>.part(share: (Int) -> Double): Double = indices.sumOf { this[it] + decibels(maxOf(share(it), LEAST_SHARE)) } / size

    /** 晚了几帧，算到小数：差半帧，高音就少算一成，听着像是杂音 */
    private fun slipOf(match: DoubleArray): Double {
        val whole = (-SLIP..SLIP).maxBy { match[it.mod(match.size)] }
        val (before, most, after) = listOf(-1, 0, 1).map { match[(whole + it).mod(match.size)] }
        val bend = before - 2 * most + after
        return if (bend < 0) whole + ((before - after) / (2 * bend)).coerceIn(-0.5, 0.5) else whole.toDouble()
    }

    /** 这个频率上，两遍里一样的有多少；[slip] 是 [now] 晚了几帧 */
    private fun same(now: Spectrum, before: Spectrum, bin: Int, slip: Double): Double {
        val turn = 2 * PI * bin * slip / FindingSound.PERIOD
        return (now.re[bin] * before.re[bin] + now.im[bin] * before.im[bin]) * cos(turn) -
            (now.im[bin] * before.re[bin] - now.re[bin] * before.im[bin]) * sin(turn)
    }

    private fun IntRange.middle(of: (Int) -> Double): Double = DoubleArray(count()) { of(first + it) }.also { it.sort() }.let { it[it.size / 2] }

    private val left by lazy { spectrumOf(FindingSound.left, 0) }
    private val right by lazy { spectrumOf(FindingSound.right, 0) }

    /** 听到的是右耳机。左右合成一路时两份一样清楚，不算 */
    fun isRight(samples: FloatArray, until: Int): Boolean {
        val now = spectrumOf(samples, until - FindingSound.PERIOD)
        return match(now, right).peak() > match(now, left).peak() * CLEARLY
    }

    /** 第 n 个是把 [other] 往后挪 n 帧以后，和 [now] 有多像。每个频率一票，哪怕啸叫比耳机还响也盖不过去 */
    private fun match(now: Spectrum, other: Spectrum): DoubleArray {
        val both = Spectrum(FindingSound.PERIOD)
        for (bin in whole) {
            val size = sqrt(now.power(bin) * other.power(bin))
            if (size == 0.0) continue
            both.re[bin] = (now.re[bin] * other.re[bin] + now.im[bin] * other.im[bin]) / size
            both.im[bin] = (now.im[bin] * other.re[bin] - now.re[bin] * other.im[bin]) / size
            both.re[both.re.size - bin] = both.re[bin]
            both.im[both.im.size - bin] = -both.im[bin]
        }
        both.transform(backwards = true)
        return both.re
    }

    /** 首尾淡掉，电流声、啸叫才不会漏到别的频率上，两遍漏得一样就像是耳机放的 */
    private val window = DoubleArray(FindingSound.PERIOD) { LOUDER * sin(PI * it / FindingSound.PERIOD).pow(2) }

    private fun spectrumOf(samples: FloatArray, from: Int, window: DoubleArray? = null): Spectrum {
        val spectrum = Spectrum(FindingSound.PERIOD)
        for (i in spectrum.re.indices) spectrum.re[i] = samples[from + i] * (window?.get(i) ?: 1.0)
        spectrum.transform(backwards = false)
        return spectrum
    }
}
