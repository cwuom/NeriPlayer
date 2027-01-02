package moe.ouom.neriplayer.core.player.spatial.sink

import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SpatialAudioSinkTest {
    private val host = FakeHost()
    private val output = RecordingSink()
    private val leveling = Halving()
    private var surround = false
    private var now = 0L
    private val sink = SpatialAudioSink(output, host, leveling, { surround = it }) { now }

    @Test
    fun `a prepared song comes out in six channels and keeps its timing`() {
        play(song("a"), offsetUs = 1_000_000L)
        repeat(4) { feed(from = it * 500, count = 500, atUs = 1_000_000L + timeOf(it * 500)) }
        sink.playToEndOfStream()

        assertEquals(listOf(2, 6), output.channels)
        assertTrue(surround)
        assertEquals("every frame, in order", (0 until 2_000).toList(), output.lefts())
        assertEquals(output.times.sorted(), output.times)
        assertEquals("the first frame keeps its time", 1_000_000L, output.times.first())
        assertEquals("the song starts at its own beginning", listOf(0.0), host.renderers.single().starts)
        assertTrue(sink.isEnded)
    }

    @Test
    fun `sound rendered by the app stays in two channels and the system is told to leave it alone`() {
        val music = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).build()
        sink.setAudioAttributes(music)
        host.route = SpatialRoute.APP
        host.playable = false
        play(song("a"))
        feed(0, 1_000)
        assertEquals("phones without spatial audio can do this too", listOf(2, 2), output.channels)
        assertTrue(surround)
        assertEquals(C.SPATIALIZATION_BEHAVIOR_NEVER, output.attributes.last().spatializationBehavior)
        assertTrue(output.attributes.last().isContentSpatialized)

        val louder = music.buildUpon().setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        sink.setAudioAttributes(louder)
        assertEquals("a change in between does not undo it", C.SPATIALIZATION_BEHAVIOR_NEVER, output.attributes.last().spatializationBehavior)

        host.route = null
        feed(1_000, 1_000)
        assertEquals(louder, output.attributes.last())
        assertFalse(surround)
        assertEquals((0 until 2_000).toList(), output.lefts())
    }

    @Test
    fun `who renders can change in the middle of a song without losing anything`() {
        sink.setAudioAttributes(AudioAttributes.DEFAULT)
        play(song("a"))
        feed(0, 1_000)
        host.route = SpatialRoute.APP
        feed(1_000, 1_000)
        host.route = SpatialRoute.SYSTEM
        feed(2_000, 1_000)
        sink.playToEndOfStream()

        assertEquals(listOf(6, 2, 6), host.renderers.map { it.channels })
        assertEquals(listOf(true, true, false), host.renderers.map { it.released })
        assertEquals((0 until 3_000).toList(), output.lefts())
        assertEquals(6, output.channels.last())
        assertEquals(AudioAttributes.DEFAULT, output.attributes.last())
    }

    @Test
    fun `a renderer that was loaded for the other way is not used`() {
        host.instant = false
        play(song("a"))
        host.route = SpatialRoute.APP
        val first = buffer(0, 100)
        assertFalse(sink.handleBuffer(first, 0L, 1))
        host.finishLoading()
        assertTrue(sink.handleBuffer(first, 0L, 1))
        assertEquals(listOf(2), host.renderers.map { it.channels })
        assertEquals(listOf(2, 2), output.channels)
    }

    @Test
    fun `songs that cannot be rendered now, and everything while it is off, stay untouched`() {
        host.known.clear()
        play(song("a"))
        feed(0, 500)
        assertEquals(listOf(2), output.channels)
        assertFalse(surround)

        host.known += "a"
        host.wanted = false
        play(song("a"))
        feed(0, 500, 9_000_000L)
        assertEquals(listOf(2, 2), output.channels)
        assertEquals(0, host.renderers.size)
    }

    @Test
    fun `mono, unknown items and formats the phone refuses stay untouched`() {
        play(song("a"), channels = 1)
        feed(0, 100, channels = 1)
        sink.configure(AudioSink.AudioSinkConfig.Builder(pcm(2)).build())
        feed(0, 100, 5_000_000L)
        host.playable = false
        play(song("a"))
        feed(0, 100, 9_000_000L)

        assertEquals(listOf(1, 2, 2), output.channels)
        assertEquals("whoever shows it can tell", listOf(false, true, true), host.fitting)
        assertTrue("a renderer that is not used is given back", host.renderers.all { it.released })
    }

    @Test
    fun `the first buffer waits a moment for the result, but not for long`() {
        host.instant = false
        play(song("a"))
        val first = buffer(0, 100)
        assertFalse(sink.handleBuffer(first, 0L, 1))
        assertEquals(100 * 4, first.remaining())
        now += 1_000L
        assertTrue(sink.handleBuffer(first, 0L, 1))
        assertEquals(listOf(2), output.channels)

        host.finishLoading()
        assertTrue("it came too late", host.renderers.single().released)
        feed(100, 100)
        assertEquals(listOf(2), output.channels)
    }

    @Test
    fun `a result that cannot be read plays the original`() {
        host.failure = IOException("broken")
        play(song("a"))
        feed(0, 100)
        assertEquals(listOf(2), output.channels)
    }

    @Test
    fun `turning it off in the middle loses nothing`() {
        play(song("a"))
        feed(0, 1_000)
        host.wanted = false
        feed(1_000, 1_000)

        assertEquals(listOf(2, 6, 2), output.channels)
        assertEquals((0 until 2_000).toList(), output.lefts())
        assertFalse(surround)
        assertTrue(host.renderers.single().released)

        host.wanted = true
        feed(2_000, 1_000)
        sink.playToEndOfStream()
        assertEquals(listOf(2, 6, 2, 6), output.channels)
        assertEquals((0 until 3_000).toList(), output.lefts())
        assertEquals("it goes on from the middle of the song", 0.25, host.renderers.last().starts.single(), 1e-9)
    }

    @Test
    fun `the next song starts with its own result after the last one has played out`() {
        play(song("a"))
        feed(0, 1_000)
        sink.setOutputStreamOffsetUs(timeOf(1_000))
        sink.handleDiscontinuity()
        sink.configure(config(song("b")))
        assertEquals("the end of the first song is still held", listOf(2, 6), output.channels)
        assertEquals(0, output.discontinuities)

        feed(1_000, 1_000)
        sink.playToEndOfStream()

        assertEquals(listOf(2, 6, 2, 6), output.channels)
        assertEquals((0 until 2_000).toList(), output.lefts())
        assertEquals(1, output.discontinuities)
        assertEquals(listOf("a", "b"), host.renderers.map { it.name })
        assertEquals(0.0, host.renderers.last().starts.single(), 1e-9)
        assertTrue(host.renderers.first().released)
    }

    @Test
    fun `a jump starts over at the new place`() {
        play(song("a"))
        feed(0, 1_000)
        sink.flush()
        assertEquals(1, output.flushes)
        feed(5_000, 500)
        // 没有告诉就跳过去的，也要重新对位置
        feed(9_000, 500)

        assertEquals(listOf(0.0, 0.625, 1.125), host.renderers.single().starts)
        assertEquals(1, output.discontinuities)
        val heard = output.lefts()
        assertEquals("the part before the unannounced jump is complete", (5_000 until 5_500).toList(), heard.filter { it in 5_000 until 9_000 })
    }

    @Test
    fun `an output that is full takes the rest later`() {
        play(song("a"))
        output.accepting = false
        val block = buffer(0, 5_000)
        assertFalse(sink.handleBuffer(block, 0L, 1))
        assertFalse(sink.handleBuffer(block, 0L, 1))
        assertTrue(sink.hasPendingData())
        sink.playToEndOfStream()
        assertFalse(sink.isEnded)
        output.accepting = true
        assertTrue(sink.handleBuffer(block, 0L, 1))
        sink.playToEndOfStream()
        assertEquals((0 until 5_000).toList(), output.lefts())
        assertTrue(sink.isEnded)
    }

    @Test
    fun `loudness is levelled before the song is spread out`() {
        leveling.enabled = true
        play(song("a"))
        feed(0, 1_000)
        sink.playToEndOfStream()
        assertEquals((0 until 1_000).map { it / 2 }, output.lefts())
        assertEquals(1, leveling.buffers)
    }

    @Test
    fun `an output that refuses six channels goes on in stereo`() {
        output.refused = 6
        play(song("a"))
        feed(0, 500)
        assertEquals(listOf(2, 2), output.channels)
        assertEquals((0 until 500).toList(), output.lefts())
        assertFalse(surround)

        output.refused = 2
        assertThrows(AudioSink.ConfigurationException::class.java) { sink.configure(config(song("a"))) }
    }

    @Test
    fun `switching in the middle does not trim the start of the song again`() {
        host.wanted = false
        sink.configure(config(song("a"), delay = 576))
        feed(0, 1_000)
        host.wanted = true
        feed(1_000, 1_000)
        host.wanted = false
        feed(2_000, 1_000)
        assertEquals(listOf(2, 6, 2), output.channels)
        assertEquals(listOf(576, 0, 0), output.delays)

        host.wanted = true
        sink.configure(config(song("b"), delay = 576))
        feed(3_000, 1_000)
        assertEquals("a song that starts in six channels is still trimmed once", listOf(576, 576), output.delays.takeLast(2))
    }

    @Test
    fun `an output that cannot be opened lets the player start the song again in stereo`() {
        output.broken = 6
        play(song("a"))
        val error = assertThrows(AudioSink.InitializationException::class.java) { feed(0, 5_000) }
        assertTrue("the player only tries again when it may", error.isRecoverable)
        assertEquals(1, host.refusals)

        sink.flush()
        feed(0, 5_000)
        assertEquals(listOf(2, 6, 2), output.channels)
        assertEquals((0 until 5_000).toList(), output.lefts())
    }

    @Test
    fun `a song that ends before the output is opened can be started again too`() {
        output.broken = 6
        play(song("a"))
        feed(0, HELD / 2)
        assertFalse("nothing was heard yet", sink.isEnded)
        val error = assertThrows(AudioSink.WriteException::class.java) { sink.playToEndOfStream() }
        assertTrue(error.isRecoverable)
        assertTrue(error.cause is AudioSink.InitializationException)
        assertEquals(1, host.refusals)
    }

    @Test
    fun `the output plays out what it has before the channels change`() {
        play(song("a"))
        feed(0, 1_000)
        output.playout = 3
        host.wanted = false
        val next = buffer(1_000, 500)
        repeat(3) { assertFalse(sink.handleBuffer(next, timeOf(1_000), 1)) }
        assertEquals("it still plays", listOf(2, 6), output.channels)

        assertTrue(sink.handleBuffer(next, timeOf(1_000), 1))
        assertEquals(listOf(2, 6, 2), output.channels)
        assertEquals((0 until 1_500).toList(), output.lefts())
    }

    @Test
    fun `it can be switched back while the output plays out`() {
        play(song("a"))
        feed(0, 1_000)
        output.playout = 2
        host.wanted = false
        assertFalse(sink.handleBuffer(buffer(1_000, 500), timeOf(1_000), 1))
        host.wanted = true
        feed(1_000, 500)
        sink.playToEndOfStream()
        assertEquals(listOf(2, 6), output.channels)
        assertEquals((0 until 1_500).toList(), output.lefts())
    }

    @Test
    fun `the next song waits for an output that is playing out`() {
        host.wanted = false
        play(song("a"))
        feed(0, 500)
        output.playout = 2
        host.wanted = true
        assertFalse(sink.handleBuffer(buffer(500, 500), timeOf(500), 1))
        play(song("b"))
        feed(500, 500)
        sink.playToEndOfStream()

        assertEquals(listOf(2, 2, 6), output.channels)
        assertEquals((0 until 1_000).toList(), output.lefts())
        assertEquals(listOf("a" to true, "b" to false), host.renderers.map { it.name to it.released })
    }

    @Test
    fun `turning it off right after a jump does not play what was before the jump`() {
        play(song("a"))
        feed(0, 1_000)
        sink.flush()
        host.wanted = false
        feed(5_000, 500)
        assertEquals((0 until 1_000 - HELD).toList() + (5_000 until 5_500), output.lefts())
    }

    @Test
    fun `a jump to the very end does not play what was before the jump`() {
        play(song("a"))
        feed(0, 1_000)
        sink.flush()
        sink.playToEndOfStream()
        assertEquals((0 until 1_000 - HELD).toList(), output.lefts())
        assertTrue(sink.isEnded)
    }

    @Test
    fun `reset and release give the renderer back`() {
        play(song("a"))
        feed(0, 500)
        sink.reset()
        assertTrue(host.renderers.single().released)
        assertFalse(surround)
        sink.release()
    }

    private fun song(name: String): MediaItem = MediaItem.Builder().setUri("https://example.com/$name").setTag(name).build()

    private fun play(item: MediaItem, offsetUs: Long = 0L, channels: Int = 2) {
        sink.setOutputStreamOffsetUs(offsetUs)
        sink.configure(config(item, channels))
    }

    private fun config(item: MediaItem, channels: Int = 2, delay: Int = 0): AudioSink.AudioSinkConfig {
        val timeline = SinglePeriodTimeline(60_000_000L, true, false, false, null, item)
        return AudioSink.AudioSinkConfig.Builder(pcm(channels).buildUpon().setEncoderDelay(delay).build()).setTimeline(timeline)
            .setMediaPeriodId(MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0))).build()
    }

    private fun feed(from: Int, count: Int, atUs: Long = timeOf(from), channels: Int = 2) {
        val data = buffer(from, count, channels)
        var tries = 0
        while (!sink.handleBuffer(data, atUs, 1)) check(++tries < 10) { "the sink does not go on" }
        assertEquals(0, data.remaining())
    }

    private fun timeOf(frame: Int): Long = frame * C.MICROS_PER_SECOND / RATE

    /** 左声道是帧号，右声道是负的帧号 */
    private fun buffer(from: Int, count: Int, channels: Int = 2): ByteBuffer {
        val data = ByteBuffer.allocate(count * channels * 2).order(ByteOrder.nativeOrder())
        repeat(count) { frame -> repeat(channels) { data.putShort((if (it == 0) from + frame else -(from + frame)).toShort()) } }
        data.flip()
        return data
    }

    private class Halving : BaseAudioProcessor() {
        var enabled = false
        var buffers = 0

        override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
            if (enabled) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET

        override fun queueInput(inputBuffer: ByteBuffer) {
            buffers++
            val out = replaceOutputBuffer(inputBuffer.remaining())
            while (inputBuffer.hasRemaining()) out.putShort((inputBuffer.getShort() / 2).toShort())
            out.flip()
        }
    }

    private class RecordingSink : ForwardingAudioSink(mock(AudioSink::class.java)) {
        var accepting = true
        var refused = 0
        var broken = 0
        val channels = mutableListOf<Int>()
        val delays = mutableListOf<Int>()
        val times = mutableListOf<Long>()
        val attributes = mutableListOf<AudioAttributes>()
        var flushes = 0
        var discontinuities = 0

        /** 叫它放完以后，还要问几次才真的放完 */
        var playout = 0
        private val heard = mutableListOf<Int>()
        private var opened = false
        private var ended = false

        fun lefts(): List<Int> = heard

        override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
            val format = audioSinkConfig.format
            if (format.channelCount == refused) throw AudioSink.ConfigurationException("refused", format)
            channels += format.channelCount
            delays += format.encoderDelay
        }

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            if (!accepting) return false
            check(!ended) { "it was told that nothing follows" }
            if (channels.last() == broken) throw AudioSink.InitializationException(0, RATE, 0, 0, 0, pcm(broken), false, null)
            opened = true
            times += presentationTimeUs
            while (buffer.hasRemaining()) {
                heard += buffer.getShort().toInt()
                repeat(channels.last() - 1) { buffer.getShort() }
            }
            return true
        }

        override fun setAudioAttributes(audioAttributes: AudioAttributes) {
            attributes += audioAttributes
        }

        override fun handleDiscontinuity() {
            discontinuities++
        }

        override fun playToEndOfStream() {
            ended = true
        }

        override fun isEnded(): Boolean = !opened || ended && playout-- <= 0

        override fun hasPendingData(): Boolean = false

        override fun flush() {
            flushes++
            opened = false
            ended = false
        }
    }

    private companion object {
        /** 播放链最低只认这个采样率，一帧 125 微秒 */
        const val RATE = 8_000

        fun pcm(channels: Int): Format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(C.ENCODING_PCM_16BIT).setChannelCount(channels).setSampleRate(RATE).build()
    }
}
