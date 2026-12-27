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
 * 这里一律不裁，改为把时间整体提前同样多，从哪里开始放都一样准
 */
internal class LanRecordingTimelineSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    private var leadUs = 0L

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        val isPcm = Util.isEncodingLinearPcm(inputFormat.pcmEncoding) && inputFormat.sampleRate > 0
        leadUs = if (isPcm) inputFormat.encoderDelay * C.MICROS_PER_SECOND / inputFormat.sampleRate else 0
        val uncut = if (isPcm) inputFormat.buildUpon().setEncoderDelay(0).setEncoderPadding(0).build() else inputFormat
        super.configure(uncut, specifiedBufferSize, outputChannels)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean =
        super.handleBuffer(buffer, presentationTimeUs - leadUs, encodedAccessUnitCount)
}
