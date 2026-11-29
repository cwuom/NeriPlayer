package moe.ouom.neriplayer.core.player.audio.loudness

import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import moe.ouom.neriplayer.core.player.audio.processing.LoudnessMeasurement
import moe.ouom.neriplayer.core.player.audio.processing.PlaybackVolumeNormalizationState

/**
 * 音频渲染器把源文件的 Format.metadata 透传到 configure, 这里在播放线程同步取出响度标签,
 * 保证处理器拿到第一块 PCM 之前种子已经就位
 */
@UnstableApi
class ReplayGainTagAudioSink(
    delegate: AudioSink,
    private val onTrackLoudnessTag: (LoudnessMeasurement?) -> Unit =
        PlaybackVolumeNormalizationState::offerReplayGain
) : ForwardingAudioSink(delegate) {
    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        onTrackLoudnessTag(ReplayGainTagParser.parse(inputFormat.metadata))
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
    }
}
