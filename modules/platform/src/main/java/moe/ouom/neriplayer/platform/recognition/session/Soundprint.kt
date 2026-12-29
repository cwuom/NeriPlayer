package moe.ouom.neriplayer.platform.recognition.session

import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt
import moe.ouom.neriplayer.platform.recognition.clip.RecognitionClip

/** 一段录音画成这么多格，绕一圈正好放得下 */
const val SOUNDPRINT_BARS = 90

/** 电平表的下端；安静的房间大约在这附近 */
private const val QUIET_DB = -60f

/** 起伏比这还小就不再拉开，免得把一段平稳的底噪画得像在唱歌 */
private const val LEAST_RANGE = 0.18f
private const val LOWEST_BAR = 0.14f

/** 稍微压低中间的，鼓点和歌声才显得出来 */
private const val CONTRAST = 1.4f

/**
 * 录到现在的声音长什么样，界面照着它画。
 *
 * 高低按这一段里最轻和最响的来拉开：隔着几米听到的，和贴着喇叭听到的，都看得出起伏。
 */
class Soundprint(private val levels: FloatArray, private val now: Float) {
    private val low = levels.minOrNull() ?: 0f
    private val range = maxOf((levels.maxOrNull() ?: 0f) - low, LEAST_RANGE)

    /** 已经有声音的格数，最多 [SOUNDPRINT_BARS] */
    val filled: Int get() = levels.size

    /** 此刻有多响，0 到 1 */
    val pulse: Float get() = if (levels.isEmpty()) 0f else spread(now)

    /** 第 [bar] 格画多高，0 到 1；还没录到的是 0 */
    fun heightAt(bar: Int): Float =
        if (bar in levels.indices) LOWEST_BAR + (1 - LOWEST_BAR) * spread(levels[bar]) else 0f

    private fun spread(level: Float): Float = ((level - low) / range).coerceIn(0f, 1f).pow(CONTRAST)

    companion object {
        /** 还没有声音 */
        val Empty = Soundprint(FloatArray(0), now = 0f)
    }
}

/** 整段都已经有了的声音，例如从文件里取的一段 */
internal fun soundprintOf(clip: RecognitionClip): Soundprint {
    val samples = clip.samples
    if (samples.size < SOUNDPRINT_BARS) return Soundprint.Empty
    return Soundprint(
        levels = FloatArray(SOUNDPRINT_BARS) { bar ->
            loudness(samples, samples.size.barStart(bar), samples.size.barStart(bar + 1))
        },
        now = 0f
    )
}

/** 总共这么多采样时，第 [bar] 格从哪里开始 */
internal fun Int.barStart(bar: Int): Int = (toLong() * bar / SOUNDPRINT_BARS).toInt()

/** 这一截声音有多响，0 到 1 */
internal fun loudness(samples: FloatArray, from: Int, until: Int): Float {
    if (until <= from) return 0f
    var sum = 0f
    for (index in from until until) sum += samples[index] * samples[index]
    val decibels = 20 * log10(maxOf(sqrt(sum / (until - from)), 1e-6f))
    return ((decibels - QUIET_DB) / -QUIET_DB).coerceIn(0f, 1f)
}
