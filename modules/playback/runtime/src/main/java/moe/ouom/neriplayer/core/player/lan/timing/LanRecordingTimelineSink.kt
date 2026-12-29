@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lan.timing

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

/**
 * 让播放时间从录音本身的开头算起，各台设备说的“第几秒”才是同一处声音。
 *
 * 编码器会在开头加一小段空白。Media3 只在新开输出时裁掉它，直接跳转以后不裁，同一首歌会差出十几到几十毫秒。
 * 这里开头一律不裁，改为把时间整体提前同样多，从哪里开始放都一样准。结尾补的空白照旧裁掉。
 * 采样率很低的录音空白太长，提前那么多房间就起播不了，仍交给 Media3 裁
 */
internal class LanRecordingTimelineSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    private var leadUs = 0L

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        val format = audioSinkConfig.format
        val statedUs = statedLeadUs(format)
        val shifts = statedUs in 1..LanPrerollMediaAnchor.MAX_EARLY_US
        leadUs = if (shifts) statedUs else 0
        super.configure(if (shifts) audioSinkConfig.withFormat(format.buildUpon().setEncoderDelay(0).build()) else audioSinkConfig)
    }

    private fun statedLeadUs(format: Format): Long =
        if (Util.isEncodingLinearPcm(format.pcmEncoding) && format.sampleRate > 0) {
            format.encoderDelay * C.MICROS_PER_SECOND / format.sampleRate
        } else 0

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean =
        super.handleBuffer(buffer, presentationTimeUs - leadUs, encodedAccessUnitCount)
}

/** Media3 不能在现成的配置里换格式，只能另建一份，其余几项照抄 */
private fun AudioSink.AudioSinkConfig.withFormat(format: Format): AudioSink.AudioSinkConfig =
    AudioSink.AudioSinkConfig.Builder(format)
        .setPreferredBufferSizeOverride(preferredBufferSizeOverride)
        .setOutputChannelMapping(outputChannelMapping)
        .setTimeline(timeline)
        .setMediaPeriodId(mediaPeriodId)
        .build()
