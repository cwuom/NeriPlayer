package moe.ouom.neriplayer.core.player.audio.effects

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsInactiveReason
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsResolution
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsRuntimeStats
import moe.ouom.neriplayer.data.model.playback.effects.AudioOutputRoute
import moe.ouom.neriplayer.data.model.playback.effects.NeriDspParams
import moe.ouom.neriplayer.data.model.playback.effects.neutralDspParams
import java.util.concurrent.atomic.AtomicReference

internal class AudioEffectsRuntimeSnapshot(
    val generation: Long,
    val active: Boolean,
    val params: FloatArray,
    val usbNativeAllowed: Boolean,
    val route: AudioOutputRoute,
    val inactiveReason: AudioEffectsInactiveReason?,
    /** 空间音频正在铺开时改用这一份；代次不同，切换时播放线程会重新下发参数 */
    val besideSpatialAudio: AudioEffectsRuntimeSnapshot? = null
) {
    /** 见 [moe.ouom.neriplayer.data.model.playback.effects.remixesChannels] */
    val remixesChannels: Boolean = active && RemixParams.any { params[it] != 0f }

    val disabledParams: FloatArray by lazy(LazyThreadSafetyMode.NONE) {
        params.copyOf().also { it[NeriDspParams.MASTER_ENABLED] = 0f }
    }
}

internal data class AudioEffectsEngineStats(
    val processedFrames: Long,
    val processingNanos: Long,
    val limiterReductionDb: Float,
    val compressorReductionDb: Float,
    val sampleRate: Int
) {
    val cpuLoadPercent: Float
        get() {
            if (processedFrames <= 0L || sampleRate <= 0) return 0f
            val audioNanos = processedFrames * 1_000_000_000.0 / sampleRate
            return (processingNanos / audioNanos * 100.0).toFloat().coerceAtLeast(0f)
        }
}

internal interface AudioEffectsRuntimePublisher {
    fun publish(
        resolution: AudioEffectsResolution, besideSpatialAudio: AudioEffectsResolution, usbNativeAllowed: Boolean, route: AudioOutputRoute
    )
}

private val RemixParams = intArrayOf(NeriDspParams.MONO_MIX, NeriDspParams.CHANNEL_SWAP, NeriDspParams.VOCAL_REMOVAL_AMOUNT)

/** 每次发布两份，各占一个代次 */
private const val GENERATION_STEP = 2L

/** 设置侧发布最新参数，播放线程只读快照；按代次判断是否需要重新下发到 native */
internal object AudioEffectsRuntimeState : AudioEffectsRuntimePublisher {
    private val snapshot = AtomicReference(
        AudioEffectsRuntimeSnapshot(
            generation = 0L,
            active = false,
            params = neutralDspParams(),
            usbNativeAllowed = false,
            route = AudioOutputRoute.SPEAKER,
            inactiveReason = AudioEffectsInactiveReason.DISABLED
        )
    )
    // 播放线程和设置侧同时改统计、各写各的字段，只能用 update 原子地读改写
    private val mutableStats = MutableStateFlow(AudioEffectsRuntimeStats())
    val stats: StateFlow<AudioEffectsRuntimeStats> = mutableStats.asStateFlow()

    private val mutableRemixing = MutableStateFlow(false)

    /** 见 [AudioEffectsRuntimeSnapshot.remixesChannels]；[stats] 里看不出它变了 */
    val remixing: StateFlow<Boolean> = mutableRemixing.asStateFlow()

    fun current(): AudioEffectsRuntimeSnapshot = snapshot.get()

    override fun publish(
        resolution: AudioEffectsResolution, besideSpatialAudio: AudioEffectsResolution, usbNativeAllowed: Boolean, route: AudioOutputRoute
    ) {
        while (true) {
            val previous = snapshot.get()
            val beside = AudioEffectsRuntimeSnapshot(
                generation = previous.generation + GENERATION_STEP + 1L,
                active = besideSpatialAudio.active,
                params = besideSpatialAudio.params,
                usbNativeAllowed = usbNativeAllowed,
                route = route,
                inactiveReason = besideSpatialAudio.inactiveReason
            )
            val next = AudioEffectsRuntimeSnapshot(
                generation = previous.generation + GENERATION_STEP,
                active = resolution.active,
                params = resolution.params,
                usbNativeAllowed = usbNativeAllowed,
                route = route,
                inactiveReason = resolution.inactiveReason,
                besideSpatialAudio = beside
            )
            if (snapshot.compareAndSet(previous, next)) break
        }
        mutableRemixing.update { snapshot.get().remixesChannels }
        mutableStats.update { current ->
            current.copy(
                active = resolution.active,
                route = route,
                inactiveReason = resolution.inactiveReason,
                cpuLoadPercent = if (resolution.active) current.cpuLoadPercent else 0f
            )
        }
    }

    fun publishEngineStats(stats: AudioEffectsEngineStats) {
        mutableStats.update { current ->
            current.copy(
                cpuLoadPercent = stats.cpuLoadPercent,
                limiterReductionDb = stats.limiterReductionDb,
                compressorReductionDb = stats.compressorReductionDb,
                sampleRate = stats.sampleRate
            )
        }
    }

    /** 播放链自身导致的旁路（USB 独占、格式不支持、native 不可用）优先于设置侧原因 */
    fun publishPathState(sinkReason: AudioEffectsInactiveReason?, nativeAvailable: Boolean) {
        val resolved = snapshot.get()
        val reason = sinkReason ?: resolved.inactiveReason
        val active = resolved.active && sinkReason == null
        mutableStats.update { current ->
            if (current.inactiveReason == reason && current.active == active && current.nativeAvailable == nativeAvailable) {
                current
            } else {
                current.copy(
                    active = active,
                    inactiveReason = reason,
                    nativeAvailable = nativeAvailable,
                    cpuLoadPercent = if (active) current.cpuLoadPercent else 0f
                )
            }
        }
    }
}
