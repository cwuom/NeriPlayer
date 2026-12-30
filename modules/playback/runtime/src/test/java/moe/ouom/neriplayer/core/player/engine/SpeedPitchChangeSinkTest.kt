@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.engine

import android.content.Context
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin
import moe.ouom.neriplayer.core.player.audio.output.sinkConfig
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowAudioTrack

/** 放歌途中改倍速和音调时，应用自己的音频出口要能收完上一段再接着放 */
@RunWith(RobolectricTestRunner::class)
class SpeedPitchChangeSinkTest {
    private var writes = 0
    private val listener = object : ShadowAudioTrack.OnAudioDataWrittenListener {
        override fun onAudioDataWritten(track: AudioTrack, audioData: ByteArray, format: AudioFormat) {
            // 收不完时会在同一次调用里一帧一帧写个不停，在这里打断，免得测试也卡死
            check(++writes < MAX_WRITES) { "收尾一直没有结束" }
        }
    }
    private lateinit var sink: AudioSink

    @Before
    fun setUp() {
        ShadowAudioTrack.addAudioDataListener(listener)
        sink = ExposedFactory(RuntimeEnvironment.getApplication()).sink()
        sink.configure(sinkConfig(FORMAT))
        sink.play()
    }

    @After
    fun tearDown() {
        ShadowAudioTrack.removeAudioDataListener(listener)
        sink.release()
    }

    @Test
    fun `the settings from the report keep playing after the pitch moves on`() {
        feed(FRAMES_BEFORE)
        listOf(0.9f, 0.6f, 1.4f, 1.2f).forEach { pitch ->
            sink.playbackParameters = PlaybackParameters(1.85f, pitch)
            feed(FRAMES_PER_SETTING)
        }
        sink.playbackParameters = PlaybackParameters.DEFAULT
        val before = writes
        feed(FRAMES_BEFORE)

        assertTrue("恢复原速后没有再出声", writes > before)
    }

    private fun feed(frames: Int) {
        val buffer = tone(frames)
        var rounds = 0
        while (!sink.handleBuffer(buffer, 0L, 1)) assertTrue("音频出口不再接收声音", ++rounds < MAX_FEED_ROUNDS)
    }

    private fun tone(frames: Int): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(frames * BYTES_PER_FRAME).order(ByteOrder.nativeOrder())
        repeat(frames) { index ->
            val sample = (8_000 * sin(index * 0.05)).toInt().toShort()
            buffer.putShort(sample).putShort(sample)
        }
        buffer.flip()
        return buffer
    }

    private class ExposedFactory(private val context: Context) : ReactiveRenderersFactory(context) {
        fun sink(): AudioSink = buildAudioSink(context, false, false)
    }

    private companion object {
        val FORMAT: Format = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(2)
            .setSampleRate(44_100)
            .build()
        const val BYTES_PER_FRAME = 4
        const val FRAMES_BEFORE = 4_410

        /** 1.85 倍速、0.9 音调时，用 Media3 自带的链正好收不完的长度 */
        const val FRAMES_PER_SETTING = 5_009
        const val MAX_FEED_ROUNDS = 100
        const val MAX_WRITES = 2_000
    }
}
