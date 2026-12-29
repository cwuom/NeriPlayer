package moe.ouom.neriplayer.core.player.audio.analysis

/**
 * 一首歌的逐格特征。
 *
 * 一格约 0.37 秒（[TrackFeatureExtractor.FRAMES_PER_CELL] 帧），
 * 足够分辨乐句，又让整首歌的自相似矩阵保持在几百格见方。
 */
class TrackFeatures(
    /** 每格时长，单位秒 */
    val cellSeconds: Float,
    /** K 计权响度，单位 dB，未做绝对校准 */
    val loudness: FloatArray,
    /** [BAND_COUNT] 个对数频带的能量，单位 dB，按格连续存放 */
    val bands: FloatArray,
    /** 每半音 3 档的 36 维音级能量，按格连续存放 */
    val fineChroma: FloatArray,
    /** 频谱质心，单位 Hz */
    val centroid: FloatArray,
    /** 人声频段内居中成分占比，0..1；单声道来源恒为 [UNKNOWN_CENTER] */
    val centerRatio: FloatArray,
    /** 人声频段内谐波峰的突出程度，单位 dB */
    val harmonicity: FloatArray,
    /** 起音强度包络，采样率为 [onsetRate] */
    val onset: FloatArray,
    /** 起音包络采样率，单位 Hz */
    val onsetRate: Float,
    /** 随曲内能量调整噪声底的起音包络，仅用于情绪和节拍 */
    val moodOnset: FloatArray = onset
) {
    val cellCount: Int get() = loudness.size
    val durationSeconds: Float get() = cellCount * cellSeconds

    /** 取出连续的几格 */
    fun part(cells: IntRange): TrackFeatures {
        val onsets = cellSeconds * onsetRate
        fun FloatArray.cut(width: Int) = copyOfRange(cells.first * width, (cells.last + 1) * width)
        fun FloatArray.cutOnsets() = copyOfRange((cells.first * onsets).toInt().coerceAtMost(size), ((cells.last + 1) * onsets).toInt().coerceAtMost(size))
        return TrackFeatures(
            cellSeconds = cellSeconds,
            loudness = loudness.cut(1),
            bands = bands.cut(BAND_COUNT),
            fineChroma = fineChroma.cut(FINE_CHROMA),
            centroid = centroid.cut(1),
            centerRatio = centerRatio.cut(1),
            harmonicity = harmonicity.cut(1),
            onset = onset.cutOnsets(),
            onsetRate = onsetRate,
            moodOnset = moodOnset.cutOnsets()
        )
    }

    companion object {
        const val BAND_COUNT = 20
        const val FINE_CHROMA = 36
        const val UNKNOWN_CENTER = -1f

        /** 响度与频带能量的下限，一格里没有任何声音时取这个值 */
        const val SILENCE_DB = -100f
    }
}
