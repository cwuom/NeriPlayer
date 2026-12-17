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
        val perOffset = DoubleArray(3)
        for (index in fine.indices) perOffset[index % TrackFeatures.FINE_CHROMA % 3] += fine[index].toDouble()
        val offset = perOffset.indices.maxBy { perOffset[it] }
        val average = FloatArray(CLASSES)
        val raw = Array(features.cellCount) { cell ->
            val base = cell * TrackFeatures.FINE_CHROMA
            FloatArray(CLASSES) { pitch ->
                val center = pitch * 3 + offset
                val value = fine[base + center % TrackFeatures.FINE_CHROMA] +
                    0.5f * fine[base + (center + 1) % TrackFeatures.FINE_CHROMA] +
                    0.5f * fine[base + (center + TrackFeatures.FINE_CHROMA - 1) % TrackFeatures.FINE_CHROMA]
                average[pitch] += value
                value
            }
        }
        for (pitch in average.indices) average[pitch] /= max(1, raw.size)
        raw.forEach { normalize(it, average) }
        return ChromaTrack(raw)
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
