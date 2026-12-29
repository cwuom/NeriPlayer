@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine

import android.content.Context
import android.media.AudioFormat
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.wav.WavExtractor
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import moe.ouom.neriplayer.core.player.audio.output.sinkConfig
import moe.ouom.neriplayer.core.player.lan.timing.LanHardwareAudioClock
import moe.ouom.neriplayer.core.player.lan.timing.LanHardwareRenderersFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** WAV 文件会写明每个声道该从哪个音箱出声，手机不认这样的写法时也要放得出来 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], manifest = Config.NONE)
class WavSpeakerLayoutTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Test
    fun `a mono recording marked as front center is heard in the player`() {
        assertEquals(AudioFormat.CHANNEL_OUT_MONO, player().speakersFor(wav(channels = 1, FRONT_CENTER)))
    }

    @Test
    fun `a mono recording marked as front center is heard in a room`() {
        assertEquals(AudioFormat.CHANNEL_OUT_MONO, room().speakersFor(wav(channels = 1, FRONT_CENTER)))
    }

    @Test
    fun `a stereo recording made only for the back speakers is heard`() {
        assertEquals(AudioFormat.CHANNEL_OUT_STEREO, player().speakersFor(wav(channels = 2, BACK_PAIR)))
        assertEquals(AudioFormat.CHANNEL_OUT_STEREO, room().speakersFor(wav(channels = 2, BACK_PAIR)))
    }

    @Test
    fun `surround recordings keep the speakers named in the file`() {
        val sides = AudioFormat.CHANNEL_OUT_SIDE_LEFT or AudioFormat.CHANNEL_OUT_SIDE_RIGHT
        val named = AudioFormat.CHANNEL_OUT_STEREO or AudioFormat.CHANNEL_OUT_FRONT_CENTER or
            AudioFormat.CHANNEL_OUT_LOW_FREQUENCY or sides
        assertEquals(named, player().speakersFor(wav(channels = 6, SURROUND_WITH_SIDES)))
        assertEquals(named, room().speakersFor(wav(channels = 6, SURROUND_WITH_SIDES)))
    }

    /**
     * 已知的限制：安卓 11 及更早没有高处的声道，十声道的文件在那里还放不出来，Media3 自己打开时也一样，要混成更少的声道才行。
     * 这里只保证不会照八个声道打开，那样每一帧都错位，放出来全是噪音
     */
    @Test
    @Config(sdk = [28])
    fun `a recording with ceiling speakers never plays as noise on an old phone`() {
        for (sink in listOf(player(), room())) {
            val speakers = try {
                sink.speakersFor(wav(channels = 10, SURROUND_WITH_CEILING))
            } catch (_: IllegalStateException) {
                null
            }
            assertTrue("ten channels were sent to ${speakers?.let(Integer::bitCount)}", speakers == null || Integer.bitCount(speakers) == 10)
        }
    }

    @Test
    fun `a recording without front speakers is still heard`() {
        assertEquals(AudioFormat.CHANNEL_OUT_QUAD, player().speakersFor(wav(channels = 4, CENTER_BASS_AND_BACK)))
        assertEquals(AudioFormat.CHANNEL_OUT_QUAD, room().speakersFor(wav(channels = 4, CENTER_BASS_AND_BACK)))
    }

    private fun player(): AudioSink = ExposedFactory(context).sink()

    private fun room(): AudioSink =
        LanHardwareRenderersFactory(context, LanHardwareAudioClock()).buildAudioSink(context, false, false)

    /** 打开文件并送进第一段声音，返回系统输出实际用的声道位置，没有打开就是 null */
    private fun AudioSink.speakersFor(file: ByteArray): Int? {
        val opened = OpenedOutput()
        try {
            setListener(opened)
            val format = readFormat(file)
            configure(sinkConfig(format))
            play()
            val silence = ByteBuffer.allocateDirect(FRAMES * format.channelCount * BYTES_PER_SAMPLE)
            handleBuffer(silence.order(ByteOrder.nativeOrder()), 0L, 1)
            return opened.speakers
        } finally {
            release()
        }
    }

    private fun readFormat(file: ByteArray): Format {
        val stream = ByteArrayInputStream(file)
        val reader = DataReader { target, offset, length -> stream.read(target, offset, length) }
        val input = DefaultExtractorInput(reader, 0L, file.size.toLong())
        val track = FirstTrack()
        val extractor = WavExtractor()
        extractor.init(track)
        var steps = 0
        while (track.format == null && ++steps < MAX_READS) extractor.read(input, PositionHolder())
        return checkNotNull(track.format) { "WAV 没有读出格式" }
    }

    private class FirstTrack : ExtractorOutput {
        var format: Format? = null
        private val track = object : TrackOutput by DiscardingTrackOutput() {
            override fun format(format: Format) { this@FirstTrack.format = format }
        }

        override fun track(id: Int, type: Int): TrackOutput = track
        override fun endTracks() = Unit
        override fun seekMap(seekMap: SeekMap) = Unit
    }

    private class OpenedOutput : AudioSink.Listener {
        var speakers: Int? = null

        override fun onAudioTrackInitialized(audioTrackConfig: AudioSink.AudioTrackConfig) { speakers = audioTrackConfig.channelConfig }
        override fun onPositionDiscontinuity() = Unit
        override fun onUnderrun(bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) = Unit
        override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) = Unit
    }

    private class ExposedFactory(private val context: Context) : ReactiveRenderersFactory(context) {
        fun sink(): AudioSink = buildAudioSink(context, false, false)
    }

    private companion object {
        // 微软的声道位置，每一位代表一个音箱
        const val FRONT_CENTER = 0x4
        const val BACK_PAIR = 0x30
        const val SURROUND_WITH_SIDES = 0x60F
        const val SURROUND_WITH_CEILING = 0x2D03F
        const val CENTER_BASS_AND_BACK = 0x3C
        const val FRAMES = 480
        const val BYTES_PER_SAMPLE = 2
        const val SAMPLE_RATE = 48_000
        const val MAX_READS = 20

        /** WAVE_FORMAT_EXTENSIBLE，16 位 PCM，后面跟一小段静音 */
        fun wav(channels: Int, speakers: Int): ByteArray {
            val frameBytes = channels * BYTES_PER_SAMPLE
            val dataBytes = FRAMES * frameBytes
            return ByteBuffer.allocate(68 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(60 + dataBytes).put("WAVE".toByteArray())
                .put("fmt ".toByteArray()).putInt(40)
                .putShort(0xFFFE.toShort()).putShort(channels.toShort())
                .putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * frameBytes)
                .putShort(frameBytes.toShort()).putShort(16)
                .putShort(22).putShort(16).putInt(speakers)
                .putShort(1).put(PCM_SUBFORMAT)
                .put("data".toByteArray()).putInt(dataBytes)
                .array()
        }

        val PCM_SUBFORMAT = byteArrayOf(0, 0, 0, 0, 0x10, 0, 0x80.toByte(), 0, 0, 0xAA.toByte(), 0, 0x38, 0x9B.toByte(), 0x71)
    }
}
