package moe.ouom.neriplayer.core.player.audio.analysis

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * @property bpm 0 表示没有可辨认的节拍
 * @property clarity 节拍清晰度，0..1
 * @property onsetsPerSecond 明显起音的密度
 */
internal data class Tempo(val bpm: Float, val clarity: Float, val onsetsPerSecond: Float)

internal object TempoEstimator {
    private const val MIN_BPM = 55f
    private const val MAX_BPM = 200f
    private const val PREFERRED_BPM = 102f
    private const val BPM_SPREAD = 0.8f

    /** 一拍里通常有两三个起音；明显偏少说明把拍子数快了一倍。 */
    private const val PREFERRED_ONSETS_PER_BEAT = 2.2f
    private const val DENSITY_SPREAD = 0.9f

    fun estimate(onset: FloatArray, rate: Float, checkpoint: () -> Unit = {}): Tempo {
        val mean = usableMean(onset, rate) ?: return Tempo(0f, 0f, 0f)
        val density = onsetDensity(onset, rate, mean)
        if (density == 0f) return Tempo(0f, 0f, 0f)
        val shortest = (rate * 60f / MAX_BPM).toInt().coerceAtLeast(1)
        val longest = (rate * 60f / MIN_BPM).toInt().coerceAtLeast(shortest)
        val correlation = autocorrelation(onset, (longest + 1) * 8, mean, checkpoint)
        val bestLag = (shortest..longest).maxBy { lag -> beatScore(correlation, lag, rate, density) }
        if (correlation[bestLag] <= 0f) return Tempo(0f, 0f, density)
        return Tempo(
            bpm = rate * 60f / (bestLag + parabolicOffset(correlation, bestLag)),
            clarity = correlation[bestLag].coerceIn(0f, 1f),
            onsetsPerSecond = density
        )
    }

    /**
     * 某个拍长的可信度。
     *
     * 流行音乐几乎都是二分的：真正的拍长从半拍到两小节都应该自相似。
     * 附点节奏会造出四分之三拍长的假拍，它在一拍处很像，半拍处却落在没有音符的缝里。
     */
    private fun beatScore(correlation: FloatArray, lag: Int, rate: Float, density: Float): Float {
        val bpm = rate * 60f / lag
        val metrical = peakNear(correlation, lag / 2, 1) + correlation[lag] + peakNear(correlation, lag * 2, 2) +
            peakNear(correlation, lag * 4, 2) + peakNear(correlation, lag * 8, 3)
        val familiar = closeness(bpm, PREFERRED_BPM, BPM_SPREAD)
        val populated = if (density > 0f) closeness(density * 60f / bpm, PREFERRED_ONSETS_PER_BEAT, DENSITY_SPREAD) else 1f
        return metrical.coerceAtLeast(0f) * familiar * populated
    }

    /** 拍长取整后乘倍数会偏离真正的峰，容许前后 [slack] 帧。 */
    private fun peakNear(values: FloatArray, lag: Int, slack: Int): Float {
        var best = values[lag]
        for (index in max(0, lag - slack)..minOf(values.lastIndex, lag + slack)) best = max(best, values[index])
        return best
    }

    /** 两个量相差几个八度，按高斯衰减。 */
    private fun closeness(value: Float, preferred: Float, spread: Float): Float {
        val octaves = ln(value / preferred) / ln(2f) / spread
        return exp(-0.5f * octaves * octaves)
    }

    private fun autocorrelation(onset: FloatArray, longestLag: Int, mean: Float, checkpoint: () -> Unit): FloatArray {
        val result = FloatArray(longestLag + 4)
        var zero = 0.0
        for (value in onset) zero += (value - mean) * (value - mean)
        for (lag in 1 until result.size) {
            checkpoint()
            var sum = 0.0
            for (index in 0 until onset.size - lag) {
                sum += (onset[index] - mean) * (onset[index + lag] - mean)
            }
            result[lag] = (sum / zero).toFloat()
        }
        return result
    }

    private fun parabolicOffset(values: FloatArray, peak: Int): Float {
        val left = values[peak - 1]
        val right = values[peak + 1]
        val curve = left - 2f * values[peak] + right
        return if (abs(curve) < 1e-9f) 0f else (0.5f * (left - right) / curve).coerceIn(-0.5f, 0.5f)
    }

    private fun usableMean(onset: FloatArray, rate: Float): Float? {
        if (!rate.isFinite() || rate <= 0f || onset.size < rate * 12) return null
        val mean = onset.average().toFloat()
        return mean.takeIf { it.isFinite() && it >= 1e-4f }
    }

    private fun onsetDensity(onset: FloatArray, rate: Float, mean: Float): Float {
        val gap = max(2, (rate * 0.07f).roundToInt())
        var count = 0
        var last = -gap
        for (index in 1 until onset.size - 1) {
            val value = onset[index]
            if (value < mean * 2.2f || value < onset[index - 1] || value < onset[index + 1]) continue
            if (index - last < gap) continue
            count++
            last = index
        }
        return count * rate / onset.size
    }
}
