package moe.ouom.neriplayer.core.player.audio.analysis

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 逐格的“有多满”。
 *
 * 每个分量都先按本曲自己的中位数与四分位距归一，
 * 因此安静的民谣和被压得很满的电子乐用同一把尺子。
 *
 * @property level 平滑后的综合强度，0..1
 * @property novelty 段落边界的明显程度，0..1
 */
internal class IntensityCurve(val level: FloatArray, val novelty: FloatArray)

internal object IntensityAnalyzer {
    private const val SMOOTH_SECONDS = 1.6f
    private const val NOVELTY_SECONDS = 6f
    private const val SILENCE_DROP_DB = 22f

    fun analyze(features: TrackFeatures, chroma: ChromaTrack): IntensityCurve {
        val audible = audibleRange(features)
        val loud = features.loudness.robustScale(floor = 2.5f)
        val dense = bandDensity(features).robustScale(floor = 0.08f)
        val onset = onsetPerCell(features).robustScale(floor = 0.02f)
        val bright = features.centroid.robustScale(floor = 180f)
        val vocal = vocalPresence(features).robustScale(floor = 0.05f)
        val raw = FloatArray(features.cellCount) { cell ->
            0.40f * loud[cell] + 0.20f * dense[cell] + 0.14f * onset[cell] +
                0.12f * bright[cell] + 0.14f * vocal[cell]
        }
        val level = raw.smoothed(cellsFor(SMOOTH_SECONDS, features))
        return IntensityCurve(level, novelty(features, chroma, level, audible))
    }

    /**
     * 去掉首尾静音后的格范围，全程无声时为空；静音边界再陡也不是段落边界。
     *
     * 数字静音不参与定门槛：有的文件大半是空白，中位数会落在静音上，把静音也算作有声。
     */
    internal fun audibleRange(features: TrackFeatures): IntRange {
        val sounding = features.loudness.filter { it > TrackFeatures.SILENCE_DB }
        if (sounding.isEmpty()) return IntRange.EMPTY
        val threshold = max(sounding.toFloatArray().quantile(0.5f) - SILENCE_DROP_DB, TrackFeatures.SILENCE_DB)
        return features.loudness.indexOfFirst { it > threshold }..features.loudness.indexOfLast { it > threshold }
    }

    /** 同时发声的频带占比；副歌铺满，主歌通常只占一部分。 */
    private fun bandDensity(features: TrackFeatures): FloatArray {
        val count = TrackFeatures.BAND_COUNT
        val ceiling = FloatArray(count) { band ->
            FloatArray(features.cellCount) { features.bands[it * count + band] }.quantile(0.95f)
        }
        return FloatArray(features.cellCount) { cell ->
            var sum = 0f
            for (band in 0 until count) {
                val below = ceiling[band] - features.bands[cell * count + band]
                sum += (1f - below / 24f).coerceIn(0f, 1f)
            }
            sum / count
        }
    }

    private fun onsetPerCell(features: TrackFeatures): FloatArray {
        val perCell = features.cellSeconds * features.onsetRate
        return FloatArray(features.cellCount) { cell ->
            val from = (cell * perCell).roundToInt()
            val until = ((cell + 1) * perCell).roundToInt().coerceAtMost(features.onset.size)
            var sum = 0f
            for (index in from until until) sum += features.onset[index]
            if (until > from) sum / (until - from) else 0f
        }
    }

    private fun vocalPresence(features: TrackFeatures): FloatArray = FloatArray(features.cellCount) { cell ->
        val center = features.centerRatio[cell]
        val focus = if (center == TrackFeatures.UNKNOWN_CENTER) 1f else center
        features.harmonicity[cell] * focus
    }

    /** 左右各 [NOVELTY_SECONDS] 秒均值之差：强度、音色与和声一起跳变的地方才是段落边界。 */
    private fun novelty(
        features: TrackFeatures,
        chroma: ChromaTrack,
        level: FloatArray,
        audible: IntRange
    ): FloatArray {
        val half = cellsFor(NOVELTY_SECONDS, features)
        // 采样率极低时一格有好几秒，两侧仍要各有至少一格才谈得上比较
        val shortest = (half / 3).coerceAtLeast(1)
        val bands = TrackFeatures.BAND_COUNT
        val levelSum = level.prefixSums(1)
        val bandSum = features.bands.prefixSums(bands)
        val chromaSum = FloatArray(chroma.cells.size * 12) { chroma.cells[it / 12][it % 12] }.prefixSums(12)
        val raw = FloatArray(features.cellCount) { cell ->
            val left = max(audible.first, cell - half)
            val right = minOf(audible.last + 1, cell + half)
            if (cell - left < shortest || right - cell < shortest) return@FloatArray 0f
            val rise = levelSum.meanGap(1, left, cell, right)
            val timbre = bandSum.meanGap(bands, left, cell, right) / 6f
            val harmony = chromaSum.meanGap(12, left, cell, right)
            1.2f * rise + 0.6f * timbre + 0.5f * harmony
        }
        val top = raw.quantile(0.98f).coerceAtLeast(1e-6f)
        return FloatArray(raw.size) { (raw[it] / top).coerceIn(0f, 1f) }
    }

    /** 两侧均值向量的均方根差。 */
    private fun DoubleArray.meanGap(width: Int, left: Int, center: Int, right: Int): Float {
        var sum = 0.0
        for (index in 0 until width) {
            val before = (this[center * width + index] - this[left * width + index]) / (center - left)
            val after = (this[right * width + index] - this[center * width + index]) / (right - center)
            sum += (after - before) * (after - before)
        }
        return kotlin.math.sqrt(sum / width).toFloat()
    }
}

internal fun cellsFor(seconds: Float, features: TrackFeatures): Int =
    (seconds / features.cellSeconds).roundToInt().coerceAtLeast(1)

/** 按 [width] 列交错存放的前缀和，长度比行数多一行。 */
internal fun FloatArray.prefixSums(width: Int): DoubleArray {
    val sums = DoubleArray(size + width)
    for (index in indices) sums[index + width] = sums[index] + this[index]
    return sums
}

internal fun FloatArray.quantile(fraction: Float): Float {
    if (isEmpty()) return 0f
    val sorted = sortedArray()
    return sorted[((sorted.size - 1) * fraction).roundToInt()]
}

/** 映射到 0..1：中位数落在 0.5，四分位距小于 [floor] 时不放大噪声。 */
internal fun FloatArray.robustScale(floor: Float): FloatArray {
    val median = quantile(0.5f)
    val spread = max(quantile(0.85f) - quantile(0.15f), floor)
    return FloatArray(size) { (0.5f + 0.5f * (this[it] - median) / spread).coerceIn(0f, 1f) }
}

internal fun FloatArray.smoothed(radiusCells: Int): FloatArray {
    val sums = prefixSums(1)
    val radius = (radiusCells / 2).coerceAtLeast(1)
    return FloatArray(size) { index ->
        val from = max(0, index - radius)
        val until = minOf(size, index + radius + 1)
        ((sums[until] - sums[from]) / (until - from)).toFloat()
    }
}
