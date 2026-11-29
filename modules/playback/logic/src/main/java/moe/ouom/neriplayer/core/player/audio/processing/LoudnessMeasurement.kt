package moe.ouom.neriplayer.core.player.audio.processing

import kotlin.math.pow

/**
 * 一首曲目的积分响度测量, 只记录测量值而不记录增益,
 * 这样调整最大提升或分源偏移后, 旧记录仍能按新策略换算
 *
 * @param peak 0 表示未知峰值 (例如只有 ReplayGain 增益没有峰值标签)
 */
data class LoudnessMeasurement(
    val rms: Float,
    val peak: Float,
    val durationSeconds: Float
) {
    val isUsable: Boolean
        get() = isPositiveFinite(rms) && (peak == 0f || isPositiveFinite(peak)) &&
            isPositiveFinite(durationSeconds)

    /** 只听了片段时不覆盖更完整的历史测量, 避免跳过前奏后把缓存写偏 */
    fun shouldReplace(existing: LoudnessMeasurement?): Boolean {
        if (!isUsable) return false
        if (existing == null || !existing.isUsable) return true
        return durationSeconds >= existing.durationSeconds * REPLACE_DURATION_RATIO ||
            durationSeconds >= FULL_TRACK_EQUIVALENT_SECONDS
    }

    companion object {
        /** 短于该时长的测量不写缓存, 前奏或试听片段不能代表整首歌 */
        const val MIN_CACHEABLE_SECONDS = 20f
        private const val REPLACE_DURATION_RATIO = 0.8f
        private const val FULL_TRACK_EQUIVALENT_SECONDS = 120f

        /** ReplayGain 标签按整曲扫描得出, 先验权重给到足以压住前几秒的波动 */
        const val REPLAY_GAIN_PRIOR_SECONDS = 60f

        fun fromReplayGain(trackGainDb: Float, trackPeak: Float?): LoudnessMeasurement? {
            // ReplayGain 2.0 参考响度约 -18 LUFS, 与这里 -18 dBFS 的 RMS 目标对齐, 直接换算
            val rms = VolumeNormalizer.TARGET_RMS / 10f.pow(trackGainDb / 20f)
            val peak = trackPeak?.takeIf(::isPositiveFinite) ?: 0f
            return LoudnessMeasurement(rms, peak, REPLAY_GAIN_PRIOR_SECONDS).takeIf { it.isUsable }
        }
    }
}

/** NaN 与任何数比较都为 false, 两次比较即可同时排除 NaN、无穷和非正数 */
internal fun isPositiveFinite(value: Float): Boolean = value > 0f && value <= Float.MAX_VALUE
