@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine

import android.media.AudioTrack
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.audio.HIGH_RATE_PCM_SAMPLE_RATE_HZ
import java.nio.ByteBuffer

/** 系统可能分不出这么大的缓冲，超过时值得用小一点的再试 */
private const val LARGE_BUFFER_BYTES = 1_000_000

internal class TimedHighRatePcmOutputProvider(
    delegate: AudioOutputProvider,
    private val onTrackPlayback: ((AudioTrack, Boolean) -> Unit)? = null
) :
    ForwardingAudioOutputProvider(delegate) {
    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
        val systemOutput = openOutput(config)
        val callback = onTrackPlayback
        val output = if (callback != null && systemOutput is AudioTrackAudioOutput) {
            RoutedAudioOutput(systemOutput, callback)
        } else systemOutput
        return if (config.sampleRate >= HIGH_RATE_PCM_SAMPLE_RATE_HZ &&
            Util.isEncodingLinearPcm(config.encoding)
        ) {
            if (NPLogger.isFileLoggingEnabled) {
                NPLogger.d(
                    "NERI-PlaybackTiming",
                    "audioTrack configured: sampleRate=${output.sampleRate} encoding=${config.encoding} " +
                        "bufferBytes=${config.bufferSize} bufferFrames=${output.bufferSizeInFrames}"
                )
            }
            TimedPcmOutput(output)
        } else {
            output
        }
    }

    /** Media3 从 1.11 起减到一秒就不再减，高采样率的一秒已经超过 1 MB，分不到时像以前一样接着减半 */
    private fun openOutput(config: AudioOutputProvider.OutputConfig): AudioOutput = try {
        super.getAudioOutput(config)
    } catch (failure: AudioOutputProvider.InitializationException) {
        val smaller = config.halfOfOneSecond() ?: throw failure
        runCatching { openOutput(smaller) }.getOrElse { retryFailure ->
            failure.addSuppressed(retryFailure)
            throw failure
        }
    }
}

private fun AudioOutputProvider.OutputConfig.halfOfOneSecond(): AudioOutputProvider.OutputConfig? {
    if (!Util.isEncodingLinearPcm(encoding) || bufferSize <= LARGE_BUFFER_BYTES) return null
    val frameSize = Util.getPcmFrameSize(encoding, Integer.bitCount(channelMask))
    if (bufferSize > sampleRate * frameSize) return null
    return buildUpon().setBufferSize(Util.ceilDivide(bufferSize / 2, frameSize) * frameSize).build()
}

private class RoutedAudioOutput(
    private val output: AudioTrackAudioOutput,
    private val onPlayback: (AudioTrack, Boolean) -> Unit
) : ForwardingAudioOutput(output) {
    override fun play() {
        super.play()
        onPlayback(output.audioTrack, true)
    }

    override fun release() {
        onPlayback(output.audioTrack, false)
        super.release()
    }
}

private class TimedPcmOutput(delegate: AudioOutput) : ForwardingAudioOutput(delegate) {
    private var playing = false
    private val writes = PlaybackCallTiming("audioTrack.write", ::shouldMeasure)
    private val position = PlaybackCallTiming("audioTrack.position", ::shouldMeasure, reportGaps = false)

    override fun play() {
        writes.reset()
        super.play()
        playing = true
    }

    override fun pause() {
        playing = false
        super.pause()
    }

    override fun stop() {
        playing = false
        super.stop()
    }

    override fun flush() {
        writes.reset()
        super.flush()
    }

    override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean =
        writes.measure { super.write(buffer, encodedAccessUnitCount, presentationTimeUs) }

    override fun getPositionUs(): Long = position.measure { super.getPositionUs() }

    private fun shouldMeasure(): Boolean = playing && NPLogger.isFileLoggingEnabled
}
