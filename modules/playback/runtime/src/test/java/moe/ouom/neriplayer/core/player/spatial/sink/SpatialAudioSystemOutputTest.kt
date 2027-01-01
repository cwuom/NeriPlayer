@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.spatial.sink

import android.content.Context
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioTrack
import org.robolectric.shadows.ShadowSystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 接上 Media3 真正的系统输出和播放器，看切换时会不会少声音、打不开时会不会断 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class SpatialAudioSystemOutputTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val host = FakeHost()
    private val provider = PickyProvider(context)
    private val sink = SpatialAudioSink(
        DefaultAudioSink.Builder(context).setAudioOutputProvider(provider).build(), host, Idle(), clock = SystemClock::elapsedRealtime
    )

    /** 依次写给系统的声道数和帧数 */
    private val written = Collections.synchronizedList(mutableListOf<Pair<Int, Int>>())
    private val listener = ShadowAudioTrack.OnAudioDataWrittenListener { track: AudioTrack, data: ByteArray, _: AudioFormat ->
        written += track.channelCount to data.size / (track.channelCount * Short.SIZE_BYTES)
    }

    @Before
    fun setUp() = ShadowAudioTrack.addAudioDataListener(listener)

    @After
    fun tearDown() = ShadowAudioTrack.removeAudioDataListener(listener)

    @Test
    fun `switching in the middle of a song with an empty end loses nothing`() {
        host.wanted = false
        sink.configure(config(padding = 1_105))
        sink.play()
        feed(4_000)
        host.wanted = true
        feed(5_000)
        host.wanted = false
        feed(6_000)
        sink.playToEndOfStream()

        assertEquals(listOf(2 to 4_000, 6 to 5_000, 2 to 6_000), segments())
        sink.release()
    }

    @Test
    fun `a song goes on in stereo when the system cannot open six channels`() {
        provider.refusesSurround = true
        play(durationUs = 1_000_000L)
        assertEquals(1, host.refusals)
        assertEquals(listOf(2 to RATE), segments())
    }

    @Test
    fun `a very short song is played in stereo as well`() {
        provider.refusesSurround = true
        play(durationUs = HELD / 2 * C.MICROS_PER_SECOND / RATE)
        assertEquals(1, host.refusals)
        assertEquals(listOf(2), segments().map { it.first })
    }

    @Test
    fun `six channels reach the system when it can open them`() {
        play(durationUs = 1_000_000L)
        assertEquals(0, host.refusals)
        assertEquals(listOf(6 to RATE), segments())
    }

    private fun segments(): List<Pair<Int, Int>> = synchronized(written) {
        written.fold(mutableListOf()) { all, (channels, frames) ->
            if (all.lastOrNull()?.first == channels) all[all.lastIndex] = channels to all.last().second + frames else all += channels to frames
            all
        }
    }

    /** 用真的播放器放一段静音，放到结束 */
    private fun play(durationUs: Long) {
        val renderers = RenderersFactory { handler, _, listener, _, _ ->
            arrayOf(MediaCodecAudioRenderer(context, MediaCodecSelector.DEFAULT, handler, listener, sink))
        }
        val player = ExoPlayer.Builder(context, renderers).build()
        try {
            player.setMediaSource(SilenceMediaSource.Factory().setDurationUs(durationUs).setTag("a").createMediaSource())
            player.prepare()
            player.play()
            var rounds = 0
            while (player.playbackState != Player.STATE_ENDED && player.playerError == null) {
                check(++rounds < MAX_ROUNDS) { "the song does not end, state ${player.playbackState} at ${player.currentPosition}" }
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(STEP_MS))
                val handled = CountDownLatch(1)
                Handler(player.playbackLooper).post(handled::countDown)
                check(handled.await(5, TimeUnit.SECONDS)) { "playback thread is stuck" }
            }
            assertNull(player.playerError)
        } finally {
            player.release()
        }
    }

    private var fed = 0

    private fun feed(frames: Int) {
        val data = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        val atUs = fed * C.MICROS_PER_SECOND / RATE
        var rounds = 0
        while (!sink.handleBuffer(data, atUs, 1)) {
            check(++rounds < MAX_ROUNDS) { "the output does not go on" }
            ShadowSystemClock.advanceBy(Duration.ofMillis(STEP_MS))
        }
        fed += frames
    }

    private fun config(padding: Int): AudioSink.AudioSinkConfig {
        val item = MediaItem.Builder().setUri("https://example.com/a").setTag("a").build()
        val timeline = SinglePeriodTimeline(60_000_000L, true, false, false, null, item)
        val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(2).setSampleRate(RATE).setEncoderPadding(padding).build()
        return AudioSink.AudioSinkConfig.Builder(format).setTimeline(timeline)
            .setMediaPeriodId(MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0))).build()
    }

    private class Idle : BaseAudioProcessor() {
        override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat = AudioProcessor.AudioFormat.NOT_SET
        override fun queueInput(inputBuffer: ByteBuffer) = error("not active")
    }

    /** 说得出支持 5.1，真要打开时却不行的手机 */
    private class PickyProvider(context: Context) : ForwardingAudioOutputProvider(AudioTrackAudioOutputProvider.Builder(context).build()) {
        var refusesSurround = false

        override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
            if (refusesSurround && config.channelMask == AudioFormat.CHANNEL_OUT_5POINT1) throw AudioOutputProvider.InitializationException()
            return super.getAudioOutput(config)
        }
    }

    private companion object {
        /** [SilenceMediaSource] 的采样率 */
        const val RATE = 44_100
        const val STEP_MS = 10L
        const val MAX_ROUNDS = 2_000
    }
}
