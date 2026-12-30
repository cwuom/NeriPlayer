package moe.ouom.neriplayer.core.player.audio.analysis.mood

import kotlin.math.max
import kotlin.math.tanh
import moe.ouom.neriplayer.core.player.audio.analysis.MoodCues
import moe.ouom.neriplayer.core.player.audio.analysis.MoodMeasures
import moe.ouom.neriplayer.core.player.audio.analysis.TrackFeatures

/**
 * 听一段音乐，给出效价和唤醒度的小网络：[INPUTS] 个数进，[HIDDEN] 个节点，两个数出。
 *
 * 权重是训练出来的，做法和成绩见 docs/research/music-emotion-recognition.md。
 * 输入不含音量：同一首歌整体变响，结果不变。十二个音级从最强的那个数起，所以这一部分和调无关
 */
internal object MoodNetwork {
    const val INPUTS = 44
    const val HIDDEN = 16
    private const val PITCHES = 12

    /** 比最响的频带低这么多就当作没有声音，单位 dB */
    private const val BAND_RANGE = 70f

    /** 依次是效价和唤醒度，没有限制在 0..1 */
    fun listen(inputs: FloatArray): FloatArray {
        val hidden = FloatArray(HIDDEN) { node ->
            var sum = MoodWeights.HIDDEN_BIAS[node]
            for (index in inputs.indices) sum += MoodWeights.HIDDEN[node * INPUTS + index] * inputs[index]
            tanh(sum)
        }
        return FloatArray(2) { output ->
            var sum = MoodWeights.OUTPUT_BIAS[output]
            for (node in hidden.indices) sum += MoodWeights.OUTPUT[output * HIDDEN + node] * hidden[node]
            sum
        }
    }

    /** 顺序和训练时一致，改了就要重新训练 */
    fun inputs(features: TrackFeatures, measured: MoodMeasures, rules: MoodCues): FloatArray {
        val tempo = measured.tempo
        val general = floatArrayOf(
            rules.valence,
            rules.arousal,
            tempo.bpm * tempo.clarity,
            tempo.clarity,
            tempo.onsetsPerSecond,
            measured.attack,
            measured.brightness,
            measured.brightnessSpan,
            measured.harmonicity,
            measured.span,
            measured.triads,
            features.moodOnset.average().toFloat()
        )
        return pitches(features, measured.cells) + general + bands(features, measured.cells)
    }

    /** 十二个音各占多少，从最强的那个音开始数 */
    private fun pitches(features: TrackFeatures, cells: IntArray): FloatArray {
        val sums = DoubleArray(PITCHES)
        for (cell in cells) {
            val base = cell * TrackFeatures.FINE_CHROMA
            for (fine in 0 until TrackFeatures.FINE_CHROMA) sums[fine / 3] += features.fineChroma[base + fine].toDouble()
        }
        val strongest = sums.indices.maxBy { sums[it] }
        return FloatArray(PITCHES) { (sums[(strongest + it) % PITCHES] / cells.size).toFloat() }
    }

    /** 每个频带比整体平均高多少，单位 100 dB */
    private fun bands(features: TrackFeatures, cells: IntArray): FloatArray {
        val floor = loudest(features, cells) - BAND_RANGE
        val means = DoubleArray(TrackFeatures.BAND_COUNT) { mean(features, cells, it, floor) }
        val average = means.average()
        return FloatArray(means.size) { (means[it] - average).toFloat() }
    }

    private fun loudest(features: TrackFeatures, cells: IntArray): Float {
        var loudest = Float.NEGATIVE_INFINITY
        for (cell in cells) {
            val first = cell * TrackFeatures.BAND_COUNT
            for (at in first until first + TrackFeatures.BAND_COUNT) loudest = max(loudest, features.bands[at])
        }
        return loudest
    }

    private fun mean(features: TrackFeatures, cells: IntArray, band: Int, floor: Float): Double =
        cells.sumOf { max(features.bands[it * TrackFeatures.BAND_COUNT + band], floor).toDouble() } / cells.size / 100
}
