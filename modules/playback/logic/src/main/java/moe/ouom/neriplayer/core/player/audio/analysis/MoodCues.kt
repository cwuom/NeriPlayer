package moe.ouom.neriplayer.core.player.audio.analysis

import kotlin.math.roundToInt

/**
 * 决定情绪的声学线索。
 *
 * @property arousal 唤醒度，0 沉静 1 亢奋
 * @property valence 效价，0 低落 1 明快；只含声音给出的部分，歌词在分类时再补充
 */
data class MoodCues(val arousal: Float, val valence: Float, val bpm: Int?)

/** 各线索围绕中性点取值，权重是可解释的经验值，不代表标签概率 */
internal object MoodCueReader {
    private const val MIN_ACTIVE_SECONDS = 8f
    private const val ACTIVE_RANGE_DB = 24f
    private const val MIN_CENTROID_RATIO = 1.06f
    private const val MIN_LEVEL_SPAN_DB = 0.3f
    private const val MIN_MEAN_FLUX = 0.003
    private const val MIN_ONSETS_PER_SECOND = 0.5f
    private const val MIN_CLARITY = 0.08f
    private const val OCCUPIED_SHARE = 0.02
    private const val BASS_BANDS = 5

    fun read(features: TrackFeatures, checkpoint: () -> Unit = {}): MoodCues? {
        val cells = activeCells(features) ?: return null
        val level = features.loudness.atCells(cells)
        val centroid = features.centroid.atCells(cells)
        val span = level.quantile(0.90f) - level.quantile(0.10f)
        val bands = bandProfile(features, cells)
        if (!hasMusicalVariation(centroid, span, bands.width, features.moodOnset)) return null
        checkpoint()
        val tempo = TempoEstimator.estimate(features.moodOnset, features.onsetRate, checkpoint)
        val pulse = pulse(tempo, features.moodOnset)
        val bright = scale(centroid.quantile(0.5f), 1_800f, 1_200f)
        val harmonicity = features.harmonicity.atCells(cells).quantile(0.5f)
        val rough = scale(0.91f - harmonicity, 0f, 0.06f)
        val bass = scale(bands.bass, 0.30f, 0.30f)
        // 只比较曲内的强弱落差和每格占用的频带，不使用母带的绝对响度
        val texture = (scale(bands.width, 9f, 5f) - scale(span, 6f, 6f)) / 2f
        val mode = scale(Tonality.triadBalance(features, cells), 0f, 0.05f)
        val arousal = 0.5f + 0.18f * bright + 0.14f * texture + 0.09f * rough + 0.07f * bass + 0.06f * pulse
        val valence = 0.5f + 0.25f * pulse + 0.15f * texture + 0.07f * bright + 0.08f * mode
        if (!arousal.isFinite() || !valence.isFinite()) return null
        return MoodCues(
            arousal = arousal.coerceIn(0f, 1f),
            valence = valence.coerceIn(0f, 1f),
            bpm = tempo.reliableBpm()
        )
    }

    private fun FloatArray.atCells(cells: IntArray) = FloatArray(cells.size) { this[cells[it]] }

    private fun Tempo.reliableBpm(): Int? =
        if (clarity >= MIN_CLARITY && onsetsPerSecond >= MIN_ONSETS_PER_SECOND) bpm.roundToInt() else null

    private fun pulse(tempo: Tempo, onset: FloatArray): Float {
        val attack = scale(onset.quantile(0.90f), 0.30f, 0.30f)
        val regularity = scale(tempo.clarity, 0.25f, 0.25f)
        val speed = scale(tempo.bpm, 100f, 45f) * (tempo.clarity / 0.25f).coerceIn(0f, 1f)
        return 0.4f * attack + 0.4f * regularity + 0.2f * speed
    }

    private fun activeCells(features: TrackFeatures): IntArray? {
        val audible = IntensityAnalyzer.audibleRange(features)
        if (audible.isEmpty()) return null
        val upper = features.loudness.sliceArray(audible).quantile(0.90f)
        return activeCells(features, audible, upper)
    }

    private fun activeCells(features: TrackFeatures, audible: IntRange, upper: Float): IntArray? {
        val floor = maxOf(TrackFeatures.SILENCE_DB, upper - ACTIVE_RANGE_DB)
        val cells = IntArray(audible.last - audible.first + 1)
        var count = 0
        for (cell in audible) {
            if (!features.hasValidMeasurements(cell)) return null
            if (features.loudness[cell] > floor && features.centroid[cell] > 0f) cells[count++] = cell
        }
        if (count == 0 || count * features.cellSeconds < MIN_ACTIVE_SECONDS) return null
        return cells.copyOf(count)
    }

    private fun TrackFeatures.hasValidMeasurements(cell: Int): Boolean =
        loudness[cell].isFinite() && centroid[cell].isFinite()

    private fun hasMusicalVariation(centroid: FloatArray, span: Float, width: Float, onset: FloatArray): Boolean {
        // 宽频编配的质心可能很稳定，仍可从曲内动态判断是否有变化
        if (width >= 4f && span >= 1f) return true
        if (centroid.quantile(0.90f) <= centroid.quantile(0.10f) * MIN_CENTROID_RATIO) return false
        // 浮点相位误差会抬高高频噪声和质心，至少还要有可测的动态或起音
        return span >= MIN_LEVEL_SPAN_DB || onset.average() >= MIN_MEAN_FLUX
    }

    private class BandProfile(val bass: Float, val width: Float)

    private fun bandProfile(features: TrackFeatures, cells: IntArray): BandProfile {
        val powers = DoubleArray(TrackFeatures.BAND_COUNT)
        var bass = 0.0
        var occupied = 0
        for (cell in cells) {
            var total = 0.0
            var low = 0.0
            for (band in powers.indices) {
                val db = features.bands[cell * powers.size + band]
                val power = if (db <= TrackFeatures.SILENCE_DB) 0.0 else Math.pow(10.0, db / 10.0)
                powers[band] = power
                total += power
                if (band < BASS_BANDS) low += power
            }
            if (total <= 0.0) continue
            bass += low / total
            occupied += powers.count { it >= total * OCCUPIED_SHARE }
        }
        return BandProfile((bass / cells.size).toFloat(), occupied.toFloat() / cells.size)
    }

    private fun scale(value: Float, center: Float, radius: Float): Float =
        ((value - center) / radius).coerceIn(-1f, 1f)
}
