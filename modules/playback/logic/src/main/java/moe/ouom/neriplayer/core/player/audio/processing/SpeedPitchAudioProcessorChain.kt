package moe.ouom.neriplayer.core.player.audio.processing

import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer

/**
 * 和 Media3 默认的处理链一样，只是一段声音结束时只通知变速变调一次
 *
 * Media3 收尾时会反复通知，音调低于 1 时每次通知都可能再多出一帧，这一段就永远收不完
 * 播放线程会一直停在里面，之后的歌也都放不出来，见 https://github.com/androidx/media/issues/3623
 */
@UnstableApi
class SpeedPitchAudioProcessorChain(
    vararg processors: AudioProcessor
) : DefaultAudioSink.DefaultAudioProcessorChain(*processors) {
    private val chain: Array<AudioProcessor> = super.getAudioProcessors()
        .map { if (it is SonicAudioProcessor) SingleEndAudioProcessor(it) else it }
        .toTypedArray()

    override fun getAudioProcessors(): Array<AudioProcessor> = chain
}

@UnstableApi
private class SingleEndAudioProcessor(private val processor: AudioProcessor) : AudioProcessor {
    private var endQueued = false

    override fun configure(inputAudioFormat: AudioFormat): AudioFormat = processor.configure(inputAudioFormat)

    override fun isActive(): Boolean = processor.isActive

    override fun getDurationAfterProcessorApplied(durationUs: Long): Long =
        processor.getDurationAfterProcessorApplied(durationUs)

    override fun queueInput(inputBuffer: ByteBuffer) = processor.queueInput(inputBuffer)

    override fun queueEndOfStream() {
        if (endQueued) return
        endQueued = true
        processor.queueEndOfStream()
    }

    override fun getOutput(): ByteBuffer = processor.output

    override fun isEnded(): Boolean = processor.isEnded

    override fun flush(streamMetadata: StreamMetadata) {
        endQueued = false
        processor.flush(streamMetadata)
    }

    override fun reset() {
        endQueued = false
        processor.reset()
    }
}
