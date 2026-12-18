package moe.ouom.neriplayer.core.player.audio.analysis

import kotlin.math.max
import kotlin.math.sqrt

/** 12 维音级向量序列，已按整首歌的调音偏移折叠并去均值归一。 */
internal class ChromaTrack(val cells: Array<FloatArray>)

internal object Tonality {
    private const val CLASSES = 12

    /** 先用整首歌定调音偏移，再折叠，避免现场或升调录音落在两个半音之间。 */
    fun foldChroma(features: TrackFeatures): ChromaTrack {
        val fine = features.fineChroma
        val offset = tuningOffset(fine)
        val average = FloatArray(CLASSES)
        val raw = Array(features.cellCount) { cell ->
            val pitches = FloatArray(CLASSES)
            fold(fine, cell, offset, pitches)
            for (pitch in pitches.indices) average[pitch] += pitches[pitch]
            pitches
        }
        for (pitch in average.indices) average[pitch] /= max(1, raw.size)
        raw.forEach { normalize(it, average) }
        return ChromaTrack(raw)
    }

    private fun tuningOffset(fine: FloatArray): Int {
        val perOffset = DoubleArray(3)
        for (index in fine.indices) perOffset[index % 3] += fine[index].toDouble()
        return perOffset.indices.maxBy { perOffset[it] }
    }

    private fun fold(fine: FloatArray, cell: Int, offset: Int, pitches: FloatArray) {
        val size = TrackFeatures.FINE_CHROMA
        val base = cell * size
        for (pitch in pitches.indices) {
            val center = pitch * 3 + offset
            pitches[pitch] = fine[base + center] +
                0.5f * fine[base + (center + 1) % size] +
                0.5f * fine[base + (center + size - 1) % size]
        }
    }

    // 在所有根音上比较大、小三和弦的支持度，弱线索保留在零附近
    fun triadBalance(features: TrackFeatures, cells: IntArray): Float {
        if (cells.isEmpty()) return 0f
        val offset = tuningOffset(features.fineChroma)
        val pitches = FloatArray(CLASSES)
        var sum = 0.0
        for (cell in cells) {
            fold(features.fineChroma, cell, offset, pitches)
            val energy = pitches.sum()
            if (energy <= 0f) continue
            var major = 0f
            var minor = 0f
            for (root in pitches.indices) {
                val fifth = pitches[root] + pitches[(root + 7) % CLASSES]
                major = max(major, fifth + pitches[(root + 4) % CLASSES])
                minor = max(minor, fifth + pitches[(root + 3) % CLASSES])
            }
            sum += (major - minor) / energy
        }
        return (sum / cells.size).toFloat()
    }

    /**
     * 扣掉一半的全曲平均音级再归一：
     * 同一套和弦循环整首的歌，区分度来自旋律而不是和弦。
     */
    private fun normalize(vector: FloatArray, average: FloatArray) {
        var mean = 0f
        for (pitch in vector.indices) {
            vector[pitch] -= average[pitch] * 0.5f
            mean += vector[pitch]
        }
        mean /= vector.size
        var energy = 0f
        for (pitch in vector.indices) {
            vector[pitch] -= mean
            energy += vector[pitch] * vector[pitch]
        }
        val norm = sqrt(energy).coerceAtLeast(1e-6f)
        for (pitch in vector.indices) vector[pitch] /= norm
    }
}
