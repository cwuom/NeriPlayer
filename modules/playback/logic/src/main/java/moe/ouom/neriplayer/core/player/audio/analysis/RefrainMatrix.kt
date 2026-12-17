package moe.ouom.neriplayer.core.player.audio.analysis

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** 某个片段在别处的一次复现。[offset] 是相对原片段的格数偏移，可为负。 */
internal data class Recurrence(val offset: Int, val strength: Float)

/**
 * 按“偏移”组织的自相似矩阵。
 *
 * 每个偏移存一条前缀和，任意起点、任意长度的片段与其平移副本的平均相似度都能 O(1) 取出，
 * 因此可以把所有候选窗口都试一遍，而不必先猜段落边界。
 */
internal class RefrainMatrix private constructor(
    private val size: Int,
    private val diagonals: Array<FloatArray>,
    private val mean: Float,
    private val deviation: Float
) {
    /** 片段与其偏移副本的平均相似度，换算成相对全曲背景的标准分。 */
    private fun standardScore(start: Int, length: Int, lag: Int): Float {
        val from = if (lag >= 0) start else start + lag
        val distance = abs(lag)
        if (from < 0 || from + length + distance > size) return Float.NEGATIVE_INFINITY
        val sums = diagonals[distance]
        return ((sums[from + length] - sums[from]) / length - mean) / deviation
    }

    /** 找出片段最像的至多 [limit] 处互不重叠的复现，按强度降序。 */
    fun recurrences(start: Int, length: Int, limit: Int = 4): List<Recurrence> {
        val found = ArrayList<Recurrence>(limit)
        val minimumGap = (length * 0.85f).toInt().coerceAtLeast(1)
        val scores = FloatArray(size * 2 + 1) { index ->
            val lag = index - size
            if (abs(lag) < minimumGap) Float.NEGATIVE_INFINITY else standardScore(start, length, lag)
        }
        while (found.size < limit) {
            val best = scores.indices.maxBy { scores[it] }
            if (scores[best] < MIN_SCORE) break
            found += Recurrence(best - size, ((scores[best] - MIN_SCORE) / SCORE_SPAN).coerceIn(0f, 1f))
            for (index in max(0, best - minimumGap)..minOf(scores.size - 1, best + minimumGap)) {
                scores[index] = Float.NEGATIVE_INFINITY
            }
        }
        return found
    }

    companion object {
        private const val MIN_SCORE = 1.1f
        private const val SCORE_SPAN = 2.2f
        private const val TIMBRE_WEIGHT = 0.3f

        /** 升调副歌允许整体平移的半音数，以及对应的可信度折扣。 */
        private val KEY_SHIFTS = intArrayOf(0, 1, 2, 3, -1)
        private val KEY_SHIFT_GAIN = floatArrayOf(1f, 0.94f, 0.94f, 0.9f, 0.9f)
        private const val KEY_SHIFT_SMOOTH = 24

        fun build(features: TrackFeatures, chroma: ChromaTrack, checkpoint: () -> Unit = {}): RefrainMatrix {
            val size = features.cellCount
            val smooth = smoothChroma(chroma.cells)
            val timbre = timbreVectors(features)
            val diagonals = Array(size) { lag ->
                checkpoint()
                diagonalSums(size, lag, smooth, timbre)
            }
            var sum = 0.0
            var square = 0.0
            var count = 0
            val probe = minOf(BACKGROUND_WINDOW, max(1, size / 4))
            for (lag in probe until size - probe) {
                val sums = diagonals[lag]
                var start = 0
                while (start + probe <= size - lag) {
                    val value = ((sums[start + probe] - sums[start]) / probe).toDouble()
                    sum += value
                    square += value * value
                    count++
                    start += probe / 4 + 1
                }
            }
            val mean = if (count == 0) 0.0 else sum / count
            val variance = if (count == 0) 1.0 else square / count - mean * mean
            return RefrainMatrix(size, diagonals, mean.toFloat(), sqrt(max(variance, 4e-4)).toFloat())
        }

        private const val BACKGROUND_WINDOW = 48

        /** 同一偏移下挑一个移调量走完全程，禁止逐格换调来凑相似度。 */
        private fun diagonalSums(
            size: Int,
            lag: Int,
            chroma: Array<FloatArray>,
            timbre: Array<FloatArray>
        ): FloatArray {
            val length = size - lag
            val perShift = Array(KEY_SHIFTS.size) { shift ->
                FloatArray(length) { dotShifted(chroma[it], chroma[it + lag], KEY_SHIFTS[shift]) * KEY_SHIFT_GAIN[shift] }
                    .smoothed(KEY_SHIFT_SMOOTH)
            }
            val sums = FloatArray(length + 1)
            for (index in 0 until length) {
                var best = perShift[0][index]
                for (shift in 1 until KEY_SHIFTS.size) best = max(best, perShift[shift][index] - SHIFT_COST)
                val color = timbre[index].dot(timbre[index + lag])
                sums[index + 1] = sums[index] + best * (1f - TIMBRE_WEIGHT) + color * TIMBRE_WEIGHT
            }
            return sums
        }

        private const val SHIFT_COST = 0.08f

        private fun dotShifted(left: FloatArray, right: FloatArray, shift: Int): Float {
            var sum = 0f
            for (pitch in left.indices) sum += left[pitch] * right[Math.floorMod(pitch + shift, left.size)]
            return sum
        }

        private fun FloatArray.dot(other: FloatArray): Float {
            var sum = 0f
            for (index in indices) sum += this[index] * other[index]
            return sum
        }

        private fun smoothChroma(cells: Array<FloatArray>): Array<FloatArray> = Array(cells.size) { index ->
            val previous = cells[max(0, index - 1)]
            val next = cells[minOf(cells.size - 1, index + 1)]
            FloatArray(12) { 0.25f * previous[it] + 0.5f * cells[index][it] + 0.25f * next[it] }.unit()
        }

        /** 频带能量逐带标准化后再逐格归一，只比较“形状”，不比较音量。 */
        private fun timbreVectors(features: TrackFeatures): Array<FloatArray> {
            val count = TrackFeatures.BAND_COUNT
            val center = FloatArray(count) { band ->
                FloatArray(features.cellCount) { features.bands[it * count + band] }.quantile(0.5f)
            }
            return Array(features.cellCount) { cell ->
                val row = FloatArray(count) { features.bands[cell * count + it] - center[it] }
                val mean = row.average().toFloat()
                FloatArray(count) { row[it] - mean }.unit()
            }
        }

        private fun FloatArray.unit(): FloatArray {
            var energy = 0f
            for (value in this) energy += value * value
            val norm = sqrt(energy).coerceAtLeast(1e-6f)
            return FloatArray(size) { this[it] / norm }
        }
    }
}
