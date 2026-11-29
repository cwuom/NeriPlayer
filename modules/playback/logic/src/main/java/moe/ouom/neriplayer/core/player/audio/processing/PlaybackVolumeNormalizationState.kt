package moe.ouom.neriplayer.core.player.audio.processing

import moe.ouom.neriplayer.data.model.playback.DEFAULT_PLAYBACK_LOUDNESS_MAX_BOOST_DB
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlaybackLoudnessSourceOffsets
import moe.ouom.neriplayer.data.model.playback.normalizePlaybackLoudnessMaxBoostDb
import kotlin.math.pow

/**
 * @param generation 变化时处理器丢弃当前曲目的积分并按 [seed] 重新起播
 * @param seedRevision 同一曲目内种子被补充 (例如稍后才解析到 ReplayGain) 时递增
 */
data class PlaybackVolumeNormalizationSnapshot(
    val enabled: Boolean,
    val generation: Long,
    val trackKey: String? = null,
    val seed: LoudnessMeasurement? = null,
    val seedRevision: Long = 0L,
    val sourceGain: Float = 1f,
    val maxGain: Float = decibelsToGain(DEFAULT_PLAYBACK_LOUDNESS_MAX_BOOST_DB)
)

fun interface LoudnessMeasurementSink {
    fun onMeasured(trackKey: String, measurement: LoudnessMeasurement)
}

object PlaybackVolumeNormalizationState {
    private val lock = Any()

    @Volatile
    private var snapshot = PlaybackVolumeNormalizationSnapshot(enabled = false, generation = 0L)

    // 以下字段只在 lock 内读写
    private var maxBoostDb = DEFAULT_PLAYBACK_LOUDNESS_MAX_BOOST_DB
    private var sourceOffsets = PlaybackLoudnessSourceOffsets()
    private var currentSource: PlaybackAudioSource? = null
    private var seedFromCache = false

    @Volatile
    var measurementSink: LoudnessMeasurementSink? = null

    fun updateEnabled(enabled: Boolean) = synchronized(lock) {
        val current = snapshot
        if (current.enabled == enabled) return@synchronized
        snapshot = current.copy(enabled = enabled, generation = current.generation + 1L)
    }

    /**
     * 新曲目开始; [cachedMeasurement] 是同一曲目在同一实际音源上的历史测量,
     * 优先级高于稍后从文件标签读到的 ReplayGain
     */
    fun startTrack(
        trackKey: String?,
        source: PlaybackAudioSource?,
        cachedMeasurement: LoudnessMeasurement?
    ) = synchronized(lock) {
        val seed = cachedMeasurement?.takeIf { it.isUsable }
        currentSource = source
        seedFromCache = seed != null
        val current = snapshot
        snapshot = current.copy(
            generation = current.generation + 1L,
            trackKey = trackKey,
            seed = seed,
            seedRevision = current.seedRevision + 1L,
            sourceGain = resolveSourceGainLocked()
        )
    }

    /** 播放线程在配置音频输出时调用; 已有缓存时以缓存为准, 标签只作为首播的种子 */
    fun offerReplayGain(measurement: LoudnessMeasurement?) = synchronized(lock) {
        if (measurement == null || !measurement.isUsable || seedFromCache) return@synchronized
        val current = snapshot
        if (current.seed == measurement) return@synchronized
        snapshot = current.copy(seed = measurement, seedRevision = current.seedRevision + 1L)
    }

    fun updateTuning(
        maxBoostDb: Int,
        sourceOffsets: PlaybackLoudnessSourceOffsets
    ) = synchronized(lock) {
        this.maxBoostDb = normalizePlaybackLoudnessMaxBoostDb(maxBoostDb)
        this.sourceOffsets = sourceOffsets
        val current = snapshot
        val next = current.copy(
            sourceGain = resolveSourceGainLocked(),
            maxGain = decibelsToGain(this.maxBoostDb)
        )
        if (next != current) snapshot = next
    }

    fun reportMeasurement(trackKey: String?, measurement: LoudnessMeasurement?) {
        // 可用性与覆盖规则由缓存负责, 这里只挡掉没有曲目身份或过短的测量
        if (trackKey.isNullOrBlank() || measurement == null) return
        if (measurement.durationSeconds < LoudnessMeasurement.MIN_CACHEABLE_SECONDS) return
        measurementSink?.onMeasured(trackKey, measurement)
    }

    fun current(): PlaybackVolumeNormalizationSnapshot = snapshot

    private fun resolveSourceGainLocked(): Float {
        return decibelsToGain(sourceOffsets.offsetDbFor(currentSource))
    }
}

internal fun decibelsToGain(db: Int): Float = 10f.pow(db / 20f)
