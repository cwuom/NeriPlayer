package moe.ouom.neriplayer.core.player.audio.effects

import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import moe.ouom.neriplayer.core.player.audio.output.PcmFormat
import moe.ouom.neriplayer.core.player.audio.output.PcmTransformSink
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsInactiveReason
import java.nio.ByteBuffer

private const val STATS_INTERVAL_MS = 1_000L
private const val MAX_CHANNELS = 2

internal interface AudioEffectsSinkRuntime {
    fun snapshot(): AudioEffectsRuntimeSnapshot
    fun publishEngineStats(stats: AudioEffectsEngineStats)
    fun publishPathState(sinkReason: AudioEffectsInactiveReason?, nativeAvailable: Boolean)
    fun elapsedRealtimeMs(): Long
}

internal object DefaultAudioEffectsSinkRuntime : AudioEffectsSinkRuntime {
    override fun snapshot(): AudioEffectsRuntimeSnapshot = AudioEffectsRuntimeState.current()
    override fun publishEngineStats(stats: AudioEffectsEngineStats) = AudioEffectsRuntimeState.publishEngineStats(stats)
    override fun publishPathState(sinkReason: AudioEffectsInactiveReason?, nativeAvailable: Boolean) =
        AudioEffectsRuntimeState.publishPathState(sinkReason, nativeAvailable)
    override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()
}

/** 应用自己的音效，在系统输出和 USB 独占之前处理 PCM */
@UnstableApi
internal class AudioEffectsAudioSink(
    delegate: AudioSink,
    private val usbNativeOutputActive: () -> Boolean = { false },
    /** 后面正在把这首歌铺开 */
    private val spatialOutputActive: () -> Boolean = { false },
    private val engineFactory: () -> AudioEffectsDspEngine? = NativeAudioEffectsDspEngine::createOrNull,
    private val runtime: AudioEffectsSinkRuntime = DefaultAudioEffectsSinkRuntime,
    allocateDirect: (Int) -> ByteBuffer = ByteBuffer::allocateDirect
) : PcmTransformSink(delegate, allocateDirect) {
    private var format: PcmFormat? = null
    private var engine: AudioEffectsDspEngine? = null
    private var failedGeneration: Long? = null
    private var failureReason = AudioEffectsInactiveReason.NATIVE_UNAVAILABLE
    private var engineConfigured = false
    private var engineRunning = false
    private var appliedGeneration = Long.MIN_VALUE
    private var appliedWanted = false
    private var lastStatsAtMs = 0L
    private var lastReportKey: Triple<AudioEffectsInactiveReason?, Boolean, Long>? = null
    private val statsBuffer = LongArray(AUDIO_EFFECTS_STATS_LENGTH)

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        clearPending()
        format = PcmFormat.from(audioSinkConfig.format, MAX_CHANNELS)
        failedGeneration = null
        engineConfigured = false
        engineRunning = false
        appliedGeneration = Long.MIN_VALUE
        super.configure(audioSinkConfig)
    }

    override fun flush() {
        clearPending()
        engine?.reset()
        super.flush()
    }

    override fun reset() {
        clearPending()
        releaseEngine()
        super.reset()
    }

    override fun release() {
        clearPending()
        releaseEngine()
        super.release()
    }

    override fun processIntoPending(buffer: ByteBuffer): Boolean {
        val snapshot = runtime.snapshot().let { now -> now.besideSpatialAudio?.takeIf { spatialOutputActive() } ?: now }
        val pcm = format
        if (pcm == null) {
            reportPath(if (snapshot.active) AudioEffectsInactiveReason.UNSUPPORTED_FORMAT else null, snapshot)
            return false
        }
        if (!snapshot.active && !engineRunning) {
            reportPath(null, snapshot)
            return false
        }
        if (!snapshot.usbNativeAllowed && usbNativeOutputActive()) {
            // 直通路径不能播放上个输出的淡出或混响尾音
            releaseEngine()
            reportPath(AudioEffectsInactiveReason.USB_EXCLUSIVE, snapshot)
            return false
        }
        if (buffer.remaining() < pcm.frameBytes) return false
        return processActiveBuffer(buffer, pcm, snapshot)
    }

    private fun processActiveBuffer(
        buffer: ByteBuffer, pcm: PcmFormat, snapshot: AudioEffectsRuntimeSnapshot
    ): Boolean {
        // 失败后等参数或格式变化再试，避免音频线程每个缓冲都重建引擎
        if (failedGeneration != snapshot.generation) {
            val dsp = configuredEngine(pcm)
            if (dsp != null && syncParams(dsp, snapshot) && runEngine(dsp, buffer, pcm)) {
                reportPath(null, snapshot)
                return true
            }
            failureReason = if (engine == null) {
                AudioEffectsInactiveReason.NATIVE_UNAVAILABLE
            } else {
                AudioEffectsInactiveReason.PROCESSING_FAILED
            }
            releaseEngine()
            failedGeneration = snapshot.generation
        }
        reportPath(failureReason, snapshot)
        return false
    }

    private fun runEngine(dsp: AudioEffectsDspEngine, buffer: ByteBuffer, pcm: PcmFormat): Boolean {
        val status = render(buffer, pcm.frameBytes)
        if (status < 0) return false
        engineRunning = status and AUDIO_EFFECTS_STATUS_IDLE == 0
        maybePublishStats(dsp, pcm)
        return true
    }

    override fun renderPcm(input: ByteBuffer, output: ByteBuffer, size: Int): Int =
        engine?.process(input, input.position(), output, 0, size) ?: -1

    private fun configuredEngine(pcm: PcmFormat): AudioEffectsDspEngine? {
        val current = engine ?: engineFactory()?.also { engine = it } ?: return null
        if (!engineConfigured) {
            if (!current.configure(pcm.sampleRate, pcm.channelCount, pcm.encoding)) return null
            engineConfigured = true
            appliedGeneration = Long.MIN_VALUE
        }
        return current
    }

    private fun syncParams(dsp: AudioEffectsDspEngine, snapshot: AudioEffectsRuntimeSnapshot): Boolean {
        if (appliedGeneration == snapshot.generation && appliedWanted == snapshot.active) return true
        val params = if (snapshot.active) snapshot.params else snapshot.disabledParams
        if (!dsp.setParams(params)) return false
        appliedGeneration = snapshot.generation
        appliedWanted = snapshot.active
        return true
    }

    private fun maybePublishStats(dsp: AudioEffectsDspEngine, pcm: PcmFormat) {
        val now = runtime.elapsedRealtimeMs()
        if (now - lastStatsAtMs < STATS_INTERVAL_MS) return
        lastStatsAtMs = now
        if (!dsp.readStats(statsBuffer)) return
        runtime.publishEngineStats(
            AudioEffectsEngineStats(
                processedFrames = statsBuffer[0],
                processingNanos = statsBuffer[1],
                limiterReductionDb = statsBuffer[2] / 100f,
                compressorReductionDb = statsBuffer[4] / 100f,
                sampleRate = statsBuffer[6].toInt().takeIf { it > 0 } ?: pcm.sampleRate
            )
        )
    }

    private fun reportPath(reason: AudioEffectsInactiveReason?, snapshot: AudioEffectsRuntimeSnapshot) {
        val available = reason != AudioEffectsInactiveReason.NATIVE_UNAVAILABLE
        val key = Triple(reason, available, snapshot.generation)
        if (key == lastReportKey) return
        lastReportKey = key
        runtime.publishPathState(reason, available)
    }

    private fun releaseEngine() {
        engine?.release()
        engine = null
        releaseBuffers()
        engineConfigured = false
        engineRunning = false
        appliedGeneration = Long.MIN_VALUE
    }
}
