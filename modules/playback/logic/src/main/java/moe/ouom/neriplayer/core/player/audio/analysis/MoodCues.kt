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
    fun read(features: TrackFeatures, curve: IntensityCurve, checkpoint: () -> Unit = {}): MoodCues {
        val tempo = TempoEstimator.estimate(features.onset, features.onsetRate, checkpoint)
        val audible = IntensityAnalyzer.audibleRange(features)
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
            bpm = tempo.bpm.takeIf { tempo.clarity >= MIN_CLARITY }?.roundToInt()
        )
    }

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
