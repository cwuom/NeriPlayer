package moe.ouom.neriplayer.core.player.audio.output

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import moe.ouom.neriplayer.core.player.audio.live.LiveSound
import moe.ouom.neriplayer.core.player.audio.live.SoundTap

/**
 * 把真正要放出来的声音抄一份给 [tap]
 *
 * 排在音效后面、系统输出和 USB 独占前面，两条输出都看得到。更后面的变调、音量均衡和左右平衡不影响它。
 * 没有人听时原样转交
 */
@UnstableApi
internal class LiveSoundAudioSink(delegate: AudioSink, private val tap: SoundTap = LiveSound.tap) : ForwardingAudioSink(delegate) {
    /** 下游没收完的会原样再交一次，不能重复算 */
    private var taken: ByteBuffer? = null

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
        taken = null
        val encoding = if (inputFormat.sampleMimeType == MimeTypes.AUDIO_RAW) inputFormat.pcmEncoding else C.ENCODING_INVALID
        tap.configure(inputFormat.sampleRate, inputFormat.channelCount, encoding)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (tap.wanted && taken !== buffer) tap.write(buffer, presentationTimeUs)
        val handled = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        taken = if (handled) null else buffer
        return handled
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val position = super.getCurrentPositionUs(sourceEnded)
        if (tap.wanted && position != AudioSink.CURRENT_POSITION_NOT_SET) tap.onPosition(position, playbackParameters.speed)
        return position
    }

    override fun play() {
        tap.setPlaying(true)
        super.play()
    }

    override fun pause() {
        super.pause()
        tap.setPlaying(false)
    }

    override fun flush() {
        taken = null
        tap.restart()
        super.flush()
    }

    override fun reset() {
        taken = null
        tap.restart()
        tap.setPlaying(false)
        super.reset()
    }
}
