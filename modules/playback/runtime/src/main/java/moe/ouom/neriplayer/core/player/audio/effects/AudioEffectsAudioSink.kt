package moe.ouom.neriplayer.core.player.audio.effects

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsInactiveReason
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val STATS_INTERVAL_MS = 1_000L
private val SupportedEncodings = setOf(
    C.ENCODING_PCM_16BIT,
    C.ENCODING_PCM_FLOAT,
    C.ENCODING_PCM_24BIT,
    C.ENCODING_PCM_32BIT
)

@UnstableApi
internal data class AudioEffectsPcmFormat(
    val sampleRate: Int,
    val channelCount: Int,
    val encoding: Int,
    val frameBytes: Int
) {
    companion object {
        fun from(format: Format): AudioEffectsPcmFormat? {
            if (format.sampleMimeType != MimeTypes.AUDIO_RAW) return null
            if (format.pcmEncoding !in SupportedEncodings) return null
            if (format.channelCount !in 1..2 || format.sampleRate !in 8_000..768_000) return null
            return AudioEffectsPcmFormat(
                sampleRate = format.sampleRate,
                channelCount = format.channelCount,
                encoding = format.pcmEncoding,
                frameBytes = Util.getPcmFrameSize(format.pcmEncoding, format.channelCount)
            )
        }
    }
}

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

/**
 * 在系统输出和 USB 独占之前处理 PCM。处理结果与输入等长、零延迟；
 * 下游未完全接收前持续提交同一块处理结果，输入缓冲只在全部写出后才标记为已消费
 */
@UnstableApi
internal class AudioEffectsAudioSink(
    delegate: AudioSink,
    private val usbNativeOutputActive: () -> Boolean = { false },
    private val engineFactory: () -> AudioEffectsDspEngine? = NativeAudioEffectsDspEngine::createOrNull,
    private val runtime: AudioEffectsSinkRuntime = DefaultAudioEffectsSinkRuntime,
    private val allocateDirect: (Int) -> ByteBuffer = ByteBuffer::allocateDirect
) : ForwardingAudioSink(delegate) {
    private var format: AudioEffectsPcmFormat? = null
    private var engine: AudioEffectsDspEngine? = null
    private var failedGeneration: Long? = null
    private var failureReason = AudioEffectsInactiveReason.NATIVE_UNAVAILABLE
    private var engineConfigured = false
    private var engineRunning = false
    private var appliedGeneration = Long.MIN_VALUE
    private var appliedWanted = false
    private var pendingInput: ByteBuffer? = null
    private var passthroughInput: ByteBuffer? = null
    private val emptyBuffer = ByteBuffer.allocate(0)
    private var processed = emptyBuffer
    private var staging = emptyBuffer
    private var lastStatsAtMs = 0L
    private var lastReportKey: Triple<AudioEffectsInactiveReason?, Boolean, Long>? = null
    private val statsBuffer = LongArray(AUDIO_EFFECTS_STATS_LENGTH)

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        clearPending()
        format = AudioEffectsPcmFormat.from(inputFormat)
        failedGeneration = null
        engineConfigured = false
        engineRunning = false
        appliedGeneration = Long.MIN_VALUE
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (passthroughInput === buffer) return passThrough(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (pendingInput !== buffer) {
            clearPending()
            if (!processIntoPending(buffer)) return passThrough(buffer, presentationTimeUs, encodedAccessUnitCount)
        }
        if (!super.handleBuffer(processed, presentationTimeUs, encodedAccessUnitCount)) return false
        buffer.position(buffer.limit())
        pendingInput = null
        return true
    }

    // 下游未完全接收的原始缓冲必须原样重交，音效开关只能在缓冲边界生效
    private fun passThrough(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val handled = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        passthroughInput = if (handled) null else buffer
        return handled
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

    private fun processIntoPending(buffer: ByteBuffer): Boolean {
        val snapshot = runtime.snapshot()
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
        buffer: ByteBuffer, pcm: AudioEffectsPcmFormat, snapshot: AudioEffectsRuntimeSnapshot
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

    private fun runEngine(dsp: AudioEffectsDspEngine, buffer: ByteBuffer, pcm: AudioEffectsPcmFormat): Boolean {
        val size = buffer.remaining()
        val alignedSize = size - size % pcm.frameBytes
        val input = directInput(buffer, size) ?: return false
        val output = processedBuffer(size) ?: return false
        val status = dsp.process(input, input.position(), output, 0, alignedSize)
        if (status < 0) return false
        for (index in alignedSize until size) {
            output.put(index, input.get(input.position() + index))
        }
        output.position(0)
        output.limit(size)
        engineRunning = status and AUDIO_EFFECTS_STATUS_IDLE == 0
        pendingInput = buffer
        maybePublishStats(dsp, pcm)
        return true
    }

    private fun configuredEngine(pcm: AudioEffectsPcmFormat): AudioEffectsDspEngine? {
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

    private fun scratchBuffer(size: Int): ByteBuffer? = try {
        allocateDirect(size).order(ByteOrder.nativeOrder())
    } catch (_: OutOfMemoryError) {
        // 原始 PCM 尚未消费，当前块仍可交给下游
        null
    }

    private fun directInput(buffer: ByteBuffer, size: Int): ByteBuffer? {
        if (buffer.isDirect) return buffer
        if (staging.capacity() < size) {
            staging = scratchBuffer(size) ?: return null
        }
        staging.clear()
        staging.put(buffer.duplicate())
        staging.flip()
        return staging
    }

    private fun processedBuffer(size: Int): ByteBuffer? {
        if (processed.capacity() < size) {
            processed = scratchBuffer(maxOf(size, processed.capacity() * 2)) ?: return null
        }
        processed.clear()
        return processed
    }

    private fun maybePublishStats(dsp: AudioEffectsDspEngine, pcm: AudioEffectsPcmFormat) {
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

    private fun clearPending() {
        pendingInput = null
        passthroughInput = null
    }

    private fun releaseEngine() {
        engine?.release()
        engine = null
        processed = emptyBuffer
        staging = emptyBuffer
        engineConfigured = false
        engineRunning = false
        appliedGeneration = Long.MIN_VALUE
    }
}
