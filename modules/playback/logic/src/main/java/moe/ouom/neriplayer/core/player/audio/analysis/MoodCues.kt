package moe.ouom.neriplayer.core.player.audio.analysis

import kotlin.math.roundToInt

/**
 * 决定情绪的声学线索。
 *
 * @property arousal 唤醒度，0 沉静 1 亢奋
 * @property valence 效价，0 低落 1 明快；只含声音给出的部分，歌词在分类时再补充
 */
data class MoodCues(val arousal: Float, val valence: Float, val bpm: Int?)

/** 一段音乐量出来的东西，手写规则和 mood 包里的小网络都从这里取数。[cells] 是有声音的格 */
internal class MoodMeasures(
    val cells: IntArray,
    val tempo: Tempo,
    /** 起音强度的九成分位 */
    val attack: Float,
    /** 频谱质心的中位数和起伏，单位 Hz */
    val brightness: Float,
    val brightnessSpan: Float,
    val harmonicity: Float,
    /** 曲内强弱落差，单位 dB */
    val span: Float,
    /** 低频占比，和每格占用的频带数 */
    val bass: Float,
    val width: Float,
    /** 大三和弦比小三和弦多出多少 */
    val triads: Float
)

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

    fun read(features: TrackFeatures, checkpoint: () -> Unit = {}): MoodCues? = measure(features, checkpoint)?.let(::judge)

    /** 声音证据不足、或测量值无效时返回 null */
    fun measure(features: TrackFeatures, checkpoint: () -> Unit = {}): MoodMeasures? {
        val cells = activeCells(features) ?: return null
        val level = features.loudness.atCells(cells)
        val centroid = features.centroid.atCells(cells)
        val span = level.quantile(0.90f) - level.quantile(0.10f)
        val bands = bandProfile(features, cells)
        if (!hasMusicalVariation(centroid, span, bands.width, features.moodOnset)) return null
        checkpoint()
        return MoodMeasures(
            cells = cells,
            tempo = TempoEstimator.estimate(features.moodOnset, features.onsetRate, checkpoint),
            attack = features.moodOnset.quantile(0.90f),
            brightness = centroid.quantile(0.5f),
            brightnessSpan = centroid.quantile(0.90f) - centroid.quantile(0.10f),
            harmonicity = features.harmonicity.atCells(cells).quantile(0.5f),
            span = span,
            bass = bands.bass,
            width = bands.width,
            triads = Tonality.triadBalance(features, cells)
        )
    }

    fun judge(measured: MoodMeasures): MoodCues? {
        val tempo = measured.tempo
        val attack = scale(measured.attack, 0.30f, 0.30f)
        val regularity = scale(tempo.clarity, 0.25f, 0.25f)
        val speed = scale(tempo.bpm, 100f, 45f) * (tempo.clarity / 0.25f).coerceIn(0f, 1f)
        val density = scale(tempo.onsetsPerSecond, 4f, 2f)
        val bright = scale(measured.brightness, 1_800f, 1_200f)
        val rough = scale(0.91f - measured.harmonicity, 0f, 0.06f)
        val bass = scale(measured.bass, 0.30f, 0.30f)
        // 只比较曲内的强弱落差和每格占用的频带，不使用母带的绝对响度
        val width = scale(measured.width, 9f, 5f)
        val compression = scale(6f - measured.span, 0f, 6f)
        val mode = scale(measured.triads, 0f, 0.05f)
        // 快速且密集的起音提高唤醒度，不能单凭速度把激烈的小调推向欢快
        val drive = 0.05f * speed + 0.05f * density + 0.04f * regularity + 0.02f * attack
        val arousal = 0.47f + 0.15f * bright + 0.06f * (width + compression + rough) + 0.04f * bass + drive
        // 节拍不清晰时降低它的权重，避免把听不出拍子当成低落
        val beat = regularity * (tempo.clarity / MIN_CLARITY).coerceIn(0f, 1f)
        val tone = 0.46f + 0.13f * attack + 0.09f * width + 0.06f * compression +
            0.06f * bright + 0.10f * mode
        // 音色明亮且起音密集也可能是紧张，重音、稳定节拍或大调能减弱这条线索
        val tension = bright.coerceAtLeast(0f) * density.coerceAtLeast(0f) *
            (1f - maxOf(attack, regularity, mode).coerceAtLeast(0f))
        val valence = 0.5f + 0.90f * (tone - 0.5f) + 0.09f * beat - 0.20f * tension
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
