package moe.ouom.neriplayer.core.player.audio.live

import kotlin.math.abs
import kotlin.math.ln

/**
 * 逐帧找鼓点
 *
 * 看每一段频率比上一帧响了多少，明显超过最近一秒的平均就算一下。
 * 要等下一帧才知道是不是最高点，所以 [push] 说的总是上一帧
 */
internal class OnsetMeter(rate: Int, fftSize: Int, hop: Int) {
    private val bands = SoundBands(BANDS, SoundBands.LOWEST_HZ, SoundBands.highestFor(rate), rate, fftSize)
    private val power = FloatArray(BANDS)
    private val before = FloatArray(BANDS)
    private val hopSeconds = hop.toFloat() / rate
    private val gapHops = (MIN_GAP_SECONDS / hopSeconds).toInt()
    private val settle = hopSeconds / AVERAGE_SECONDS
    private val fade = 1f - hopSeconds / STRONGEST_SECONDS
    private var average = 0f
    private var spread = 0f
    private var strongest = 0f
    private var earlier = 0f
    private var last = 0f
    private var sinceBeat = Int.MAX_VALUE / 2
    private var primed = false

    fun reset() {
        average = 0f
        spread = 0f
        earlier = 0f
        last = 0f
        sinceBeat = Int.MAX_VALUE / 2
        primed = false
    }

    /** 上一帧如果是鼓点，返回它的力度，大于 0 且不超过 1；不是就返回 0 */
    fun push(spectrum: FloatArray): Float {
        val rise = rise(spectrum)
        val threshold = average + spread * SPREADS + QUIET
        val isPeak = last > earlier && last >= rise && last > threshold
        strongest = maxOf(strongest * fade, last, QUIET * 4)
        sinceBeat++
        val beat = if (isPeak && sinceBeat > gapHops) (last / strongest).coerceIn(MIN_STRENGTH, 1f) else 0f
        if (beat > 0f) sinceBeat = 0
        average += (last - average) * settle
        spread += (abs(last - average) - spread) * settle
        earlier = last
        last = rise
        return beat
    }

    private fun rise(spectrum: FloatArray): Float {
        bands.collect(spectrum, power)
        var sum = 0f
        for (band in 0 until BANDS) {
            val now = ln(1f + power[band] * COMPRESSION)
            // 鼓和贝斯在低频，多算一点
            if (primed) sum += maxOf(0f, now - before[band]) * (if (band < LOW_BANDS) LOW_WEIGHT else 1f)
            before[band] = now
        }
        primed = true
        return sum / (BANDS + LOW_BANDS * (LOW_WEIGHT - 1f))
    }

    private companion object {
        const val BANDS = 20
        const val LOW_BANDS = 5
        const val LOW_WEIGHT = 2f
        const val COMPRESSION = 1_000f
        const val AVERAGE_SECONDS = 1f
        const val STRONGEST_SECONDS = 4f
        const val MIN_GAP_SECONDS = 0.13f
        const val SPREADS = 2.2f
        const val QUIET = 0.05f
        const val MIN_STRENGTH = 0.05f
    }
}
