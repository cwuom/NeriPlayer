package moe.ouom.neriplayer.core.player.spatial.tuning

import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import moe.ouom.neriplayer.core.player.spatial.calibration.CalibrationSweep
import moe.ouom.neriplayer.core.player.spatial.calibration.Spectrum
import moe.ouom.neriplayer.core.player.spatial.calibration.decibels
import moe.ouom.neriplayer.data.model.playback.spatial.EarTuning
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_BANDS
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_PARTS

/** 一段可以首尾相接、一直循环的声音，各声道交错着放 */
internal class TuningLoop(private val samples: FloatArray, val spatial: Boolean) {
    val width = if (spatial) SURROUND else STEREO
    val frames = samples.size / width

    /** 从第 [from] 帧起加进 [out]，响度从 [start] 匀着变到 [end] */
    fun addTo(out: FloatArray, from: Int, start: Float, end: Float) {
        val count = out.size / width
        for (frame in 0 until count) {
            val loud = start + (end - start) * frame / count
            val at = (from + frame) % frames * width
            for (channel in 0 until width) out[frame * width + channel] += samples[at + channel] * loud
        }
    }

    companion object {
        const val STEREO = 2
        const val SURROUND = 6
    }
}

/** 要送出去的一小块，[spatial] 时是六个声道 */
internal class TuningBlock(val samples: ShortArray, val spatial: Boolean)

/** 换一种声音时，旧的淡出、新的淡入，从同一个地方接着放 */
internal class TuningMixer<T>(private val loopOf: (T) -> TuningLoop) {
    private var playing: TuningLoop? = null
    private var at = 0

    fun next(wanted: T): TuningBlock {
        val before = playing
        val after = loopOf(wanted)
        // 两条路不能混在一起放，先把旧的收干净，下一块再开始新的
        val loop = if (before != null && before.spatial != after.spatial) before else after
        val mixed = FloatArray(BLOCK * loop.width)
        when {
            before == null -> after.addTo(mixed, at, 0f, 1f)
            before === after -> after.addTo(mixed, at, 1f, 1f)
            else -> {
                before.addTo(mixed, at, 1f, 0f)
                if (loop === after) after.addTo(mixed, at, 0f, 1f)
            }
        }
        playing = after.takeIf { loop === after }
        at = (at + BLOCK) % after.frames
        return TuningBlock(ShortArray(mixed.size) { (mixed[it].coerceIn(-1f, 1f) * Short.MAX_VALUE).roundToInt().toShort() }, loop.spatial)
    }

    companion object {
        /** 二十毫秒 */
        const val BLOCK = CalibrationSweep.RATE / 50
    }
}

/**
 * 微调时放的声音：像浪一样一起一伏的沙沙声
 *
 * 从低到高都有，音色变一点就听得出来；歌里不一定有那一段，旋律也会让人分心
 */
internal object TuningTone {
    /** 约 2.7 秒一遍，正好是渲染器一帧的整数倍，接缝才对得上 */
    const val PERIOD = 131_072
    private const val LOW = 40.0
    private const val HIGH = 14_000.0

    /** 比歌轻一些，戴着听不会吓一跳 */
    private const val LOUDNESS = 0.05

    /** 平常的歌左右有六成是一样的 */
    private const val SAME = 0.6

    /** 左右交错 */
    private val waves: FloatArray by lazy {
        val both = murmur(seed = 1)
        val sides = murmur(seed = 2)
        val (same, apart) = sqrt((1 + SAME) / 2) to sqrt((1 - SAME) / 2)
        FloatArray(PERIOD * TuningLoop.STEREO) { index ->
            val frame = index / TuningLoop.STEREO
            val side = if (index % TuningLoop.STEREO == 0) apart else -apart
            val swell = 0.75 - 0.25 * cos(2 * PI * frame / PERIOD)
            ((both[frame] * same + sides[frame] * side) * swell * LOUDNESS).toFloat()
        }
    }

    /** 每个八度一样响，平均响度是 1 */
    private fun murmur(seed: Long): DoubleArray {
        val random = Random(seed)
        val spectrum = Spectrum(PERIOD)
        for (bin in (LOW * PERIOD / CalibrationSweep.RATE).toInt()..(HIGH * PERIOD / CalibrationSweep.RATE).toInt()) {
            val turn = 2 * PI * random.nextDouble()
            val loud = 1 / sqrt(bin.toDouble())
            spectrum.re[bin] = loud * cos(turn)
            spectrum.im[bin] = loud * sin(turn)
            spectrum.re[PERIOD - bin] = spectrum.re[bin]
            spectrum.im[PERIOD - bin] = -spectrum.im[bin]
        }
        spectrum.transform(backwards = true)
        val usual = sqrt(spectrum.re.sumOf { it * it } / PERIOD)
        return DoubleArray(PERIOD) { spectrum.re[it] / usual }
    }

    /** 这一组的三种声音，到耳边差不多响；渲染器用不了时为空 */
    fun loops(ears: List<Float>, pair: TuningPair, render: (stereo: FloatArray, ears: List<Float>) -> FloatArray?): Map<TuningSound, TuningLoop>? {
        fun placed(tuning: EarTuning) = render(waves + waves + waves, ears.tunedBy(tuning))?.let { placed ->
            // 头一遍里渲染器刚开始，不稳；取中间那一遍
            val turn = placed.copyOfRange(PERIOD * TuningLoop.SURROUND, 2 * PERIOD * TuningLoop.SURROUND)
            TuningLoop(turn.scaled(sqrt(waves.loudness(TuningLoop.STEREO) / maxOf(turn.loudness(TuningLoop.SURROUND), QUIETEST))), spatial = true)
        }
        return mapOf(
            TuningSound.ORIGINAL to TuningLoop(waves.scaled(sqrt(louder(ears))), spatial = false),
            TuningSound.FIRST to (placed(pair.first) ?: return null),
            TuningSound.SECOND to (placed(pair.second) ?: return null)
        )
    }

    /** 同样的声音，经过系统的空间音频到了耳边是原来的几倍响 */
    private fun louder(ears: List<Float>): Double {
        val powers = (0 until HEADPHONE_BANDS).map { ears[it * HEADPHONE_PARTS + FRONT] + SAME * ears[it * HEADPHONE_PARTS + FRONT_PAIR] }
        val known = powers.filter { it > 0 }.map(::decibels)
        return if (known.isEmpty()) 1.0 else 10.0.pow(min(known.average(), MOST_LOUDER) / 10)
    }

    /** 耳朵对低音没那么敏感，低音多少差一点，不能让别的声音跟着忽大忽小，所以低音少算一些 */
    private fun FloatArray.loudness(width: Int): Double = (0 until width).sumOf { channel ->
        var low = 0.0
        var sum = 0.0
        for (at in channel until size step width) {
            low += (this[at] - low) * DEEP
            sum += (this[at] - low).let { it * it }
        }
        sum
    }

    private fun FloatArray.scaled(by: Double) = FloatArray(size) { (this[it] * by).toFloat() }

    private const val FRONT = 1
    private const val FRONT_PAIR = 3
    private const val MOST_LOUDER = 9.0
    private const val QUIETEST = 1e-9

    /** 大约 150 Hz 以下慢慢少算 */
    private const val DEEP = 2 * PI * 150 / CalibrationSweep.RATE
}
