package moe.ouom.neriplayer.core.player.audio.analysis

import kotlin.math.roundToInt

/**
 * 决定情绪的声学线索。
 *
 * @property arousal 唤醒度，0 沉静 1 亢奋
 * @property valence 效价，0 低落 1 明快；只含声音给出的部分，歌词在分类时再补充
 */
data class MoodCues(val arousal: Float, val valence: Float, val bpm: Int?)

/**
 * 系数由带情绪标签的真实歌曲拟合而来，各项输入先压到 0..1。
 *
 * 大小调与节奏快慢在这批歌里和情绪正负几乎不相关，因此没有进入公式；
 * 现代制作普遍很响，响度也不能单独说明一首歌有多激动。
 */
internal object MoodCueReader {
    private const val MIN_ACTIVE_SECONDS = 8f
    private const val ACTIVE_RANGE_DB = 24f
    private const val MIN_CENTROID_RATIO = 1.06f
    private const val MIN_LEVEL_SPAN_DB = 0.3f
    private const val MIN_MEAN_FLUX = 0.003
    private const val MIN_ONSETS_PER_SECOND = 0.5f

    fun read(features: TrackFeatures, curve: IntensityCurve, checkpoint: () -> Unit = {}): MoodCues? {
        val audible = IntensityAnalyzer.audibleRange(features)
        if (!hasMusicalVariation(features, audible)) return null
        val tempo = TempoEstimator.estimate(features.onset, features.onsetRate, checkpoint)
        val loud = scale(features.loudness.sliceArray(audible).quantile(0.7f), -20f, -6f)
        val bright = scale(features.centroid.sliceArray(audible).quantile(0.5f), 1_000f, 3_400f)
        val consonant = scale(features.harmonicity.quantile(0.5f), 0.80f, 0.95f)
        val punch = scale(features.onset.quantile(0.9f), 0.10f, 0.70f)
        val bass = scale(bassShare(features, audible), 0.10f, 0.55f)
        val drive = 0.45f * bass + 0.30f * tempo.clarity + 0.25f * punch
        // 主副歌落差大的多是抒情歌，鼓点干脆的多半轻快
        val swell = scale(curve.level.quantile(0.9f) - curve.level.quantile(0.15f), 0.12f, 0.50f)
        return MoodCues(
            arousal = 0.12f + 0.28f * loud + 0.36f * bright + 0.26f * drive - 0.15f * consonant,
            valence = 0.56f + 0.27f * punch - 0.29f * swell,
            bpm = tempo.bpm.takeIf {
                tempo.clarity >= MIN_CLARITY && tempo.onsetsPerSecond >= MIN_ONSETS_PER_SECOND
            }?.roundToInt()
        )
    }

    // 恒音的量化误差也会产生很强的周期性，先检查有声时间和音色变化，再看起音相关性
    private fun hasMusicalVariation(features: TrackFeatures, audible: IntRange): Boolean {
        if (audible.isEmpty()) return false
        val levels = features.loudness.sliceArray(audible)
        val upper = levels.quantile(0.90f)
        val cells = activeCells(features, audible, upper) ?: return false
        val centroids = FloatArray(cells.size) { features.centroid[cells[it]] }
        centroids.sort()
        if (centroids[(cells.size * 9) / 10] <= centroids[cells.size / 10] * MIN_CENTROID_RATIO) return false
        // 浮点相位误差会抬高高频噪声和频谱质心，至少还要有可测的动态或起音
        return upper - levels.quantile(0.10f) >= MIN_LEVEL_SPAN_DB || features.onset.average() >= MIN_MEAN_FLUX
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

    private fun bassShare(features: TrackFeatures, audible: IntRange): Float {
        val count = TrackFeatures.BAND_COUNT
        var low = 0.0
        var total = 0.0
        for (cell in audible) {
            for (band in 0 until count) {
                val power = Math.pow(10.0, features.bands[cell * count + band] / 10.0)
                total += power
                if (band < BASS_BANDS) low += power
            }
        }
        return if (total <= 0.0) 0f else (low / total).toFloat()
    }

    private fun scale(value: Float, low: Float, high: Float): Float = ((value - low) / (high - low)).coerceIn(0f, 1f)

    /** 40 Hz 起每带约 1/4 个十倍频程，前 5 带约到 160 Hz。 */
    private const val BASS_BANDS = 5
    private const val MIN_CLARITY = 0.08f
}
