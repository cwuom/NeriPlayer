package moe.ouom.neriplayer.core.player.karaoke.sink

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import moe.ouom.neriplayer.core.player.audio.output.sinkConfig
import moe.ouom.neriplayer.core.player.karaoke.KaraokeModelSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeRuntimeSnapshot
import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import moe.ouom.neriplayer.core.player.karaoke.engine.KaraokeStream
import moe.ouom.neriplayer.core.player.karaoke.engine.MODEL_CHANNELS
import moe.ouom.neriplayer.core.player.karaoke.engine.MixGains
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeBlocker
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeTuning
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

class KaraokeAudioSinkTest {
    private val layout = KaraokeStftLayout(fftSize = 16, hop = 4, bins = 8, frames = 2_049)
    private val model = KaraokeModelSpec("test", File("model.pte"), layout, File("runtime"))
    private val host = FakeHost()
    private val delegate = RecordingSink()
    private val sink = KaraokeAudioSink(delegate, host)

    @Test
    fun `matching levels need no model and never leak the original on seek or retry`() {
        host.snapshot = KaraokeRuntimeSnapshot(enabled = true, gains = MixGains(0f, 0f))
        sink.configure(sinkConfig(stereo16()))
        delegate.accepting = false
        assertTrue(sink.handleBuffer(pcm(96), 5_000L, 1))
        assertTrue(sink.hasPendingData())
        delegate.accepting = true
        assertFalse(sink.hasPendingData())
        assertArrayEquals(ByteArray(96 * 4), delegate.accepted.single())
        sink.flush()
        assertTrue(sink.handleBuffer(pcm(64), 2_000_000L, 1))
        assertArrayEquals(ByteArray(64 * 4), delegate.accepted.last())
        assertEquals(2_000_000L, delegate.times.last())
        sink.release()
        assertNull(host.attached)
        assertNull(host.detached)
    }

    @Test
    fun `a buffer that does not fit in memory plays the original and turns the model off`() {
        val huge = model.copy(layout = layout.copy(hop = 512, frames = 1_000_000))
        host.enable(spec = huge)
        sink.configure(sinkConfig(stereo16()))
        val original = pcm(64)
        val expected = original.toBytes()

        assertTrue(sink.handleBuffer(original, 0L, 1))

        assertArrayEquals(expected, delegate.accepted.single())
        assertEquals(listOf(huge), host.memoryShort)
        assertNull(host.attached)
    }

    @Test
    fun `the worker follows unequal levels and never overwrites a later uniform mix`() {
        val mute = KaraokeRuntimeSnapshot(enabled = true, gains = MixGains(0f, 0f), model = model)
        host.snapshot = mute
        assertFalse(mute.separates)
        assertTrue(mute.mixEnabled)
        sink.configure(sinkConfig(stereo16()))
        assertTrue(sink.handleBuffer(pcm(64), 0L, 1))
        assertNull(host.attached)
        host.enable()
        sink.flush()
        assertTrue(sink.handleBuffer(pcm(layout.windowFrames), 0L, 1))
        val working = checkNotNull(host.attached)
        working.useModel(model, layout.windowFrames)
        working.setSeparating(true)
        val late = checkNotNull(working.takeWork(ByteArray(working.windowBytes), layout.windowFrames / 2))
        host.snapshot = mute
        assertTrue(sink.handleBuffer(pcm(64), 0L, 1))
        assertSame(working, host.detached)
        assertFalse(working.publish(late, FloatArray(layout.windowFrames * MODEL_CHANNELS)))
        assertArrayEquals(ByteArray((layout.windowFrames + 128) * 4), delegate.bytesAfter(0))
    }

    @Test
    fun `raising only one stem after a mute never fades in the original during warmup`() {
        host.snapshot = KaraokeRuntimeSnapshot(enabled = true, gains = MixGains(0f, 0f), model = model)
        sink.configure(sinkConfig(stereo16()))
        assertTrue(sink.handleBuffer(pcm(64), 0L, 1))
        host.enable()
        repeat(8) { assertTrue(sink.handleBuffer(pcm(1_024), (it + 1) * 24_000L, 1)) }
        val stream = checkNotNull(host.attached)
        assertTrue(stream.progress().starved)
        assertArrayEquals(ByteArray((64 + 8_192) * 4), delegate.bytesAfter(0))
        host.snapshot = KaraokeRuntimeSnapshot()
        repeat(7) { assertTrue(sink.handleBuffer(pcm(1_024), (it + 9) * 24_000L, 1)) }
        assertArrayEquals(pcm(1_024).toBytes(), delegate.accepted.last())
    }

    @Test
    fun `leaving a uniform mute ramps back before handing buffers through`() {
        host.snapshot = KaraokeRuntimeSnapshot(enabled = true, gains = MixGains(0f, 0f), model = model)
        sink.configure(sinkConfig(stereo16()))
        assertTrue(sink.handleBuffer(pcm(8), 0L, 1))
        host.snapshot = KaraokeRuntimeSnapshot()
        repeat(6) { assertTrue(sink.handleBuffer(pcm(1024), 0L, 1)) }
        val first = ByteBuffer.wrap(delegate.accepted[1]).order(ByteOrder.LITTLE_ENDIAN)
        assertTrue(first.short.toInt() in -2..2)
        val last = pcm(64)
        assertTrue(sink.handleBuffer(last, 200_000L, 1))
        assertSame(last, delegate.buffers.last())
    }

    @Test
    fun `while karaoke is off the decoder buffer goes straight downstream`() {
        sink.configure(sinkConfig(stereo16()))
        val input = pcm(frames = 64)

        assertTrue(sink.handleBuffer(input, 1_000L, 1))

        assertSame(input, delegate.buffers.single())
        assertEquals(listOf(1_000L), delegate.times)
        assertNull(host.attached)
        assertEquals(listOf(true), host.formatSupport)
    }

    @Test
    fun `an unsupported format keeps playing untouched and is reported`() {
        host.enable()
        sink.configure(sinkConfig(stereo16(sampleRate = 32_000)))
        val input = pcm(frames = 64)

        assertTrue(sink.handleBuffer(input, 0L, 1))

        assertSame(input, delegate.buffers.single())
        assertEquals(listOf(false), host.formatSupport)
        assertNull(host.attached)
    }

    @Test
    fun `turning karaoke on mid song keeps the original flowing without a gap`() {
        sink.configure(sinkConfig(stereo16()))
        assertTrue(sink.handleBuffer(pcm(frames = 64), 0L, 1))
        host.enable()
        val input = pcm(frames = 3_000, seed = 5)
        val expected = input.toBytes()

        assertTrue(sink.handleBuffer(input, 7_000_000L, 1))

        assertFalse(input.hasRemaining())
        assertTrue(host.attached != null)
        assertArrayEquals(expected, delegate.bytesAfter(skipBuffers = 1))
        assertEquals(7_000_000L, delegate.times[1])
    }

    @Test
    fun `starting with karaoke on waits for vocals and then gives up after the timeout`() {
        host.enable()
        sink.configure(sinkConfig(stereo16()))
        val input = pcm(frames = 500)
        val expected = input.toBytes()

        assertTrue(sink.handleBuffer(input, 0L, 1))
        assertTrue(delegate.buffers.isEmpty())
        assertTrue(sink.hasPendingData())
        assertTrue(delegate.buffers.isEmpty())

        host.nowMs = 5_000L
        sink.getCurrentPositionUs(false)
        assertArrayEquals(expected, delegate.bytesAfter(skipBuffers = 0))
    }

    @Test
    fun `muting both parts is silent from the first frame`() {
        host.enable(gains = MixGains(0f, 0f))
        sink.configure(sinkConfig(stereo16()))

        assertTrue(sink.handleBuffer(pcm(frames = 500), 0L, 1))

        val output = delegate.bytesAfter(skipBuffers = 0)
        assertEquals(500 * 4, output.size)
        assertTrue(output.all { it.toInt() == 0 })
    }

    @Test
    fun `when the model has to stop the song stays at the chosen level`() {
        host.enable(gains = MixGains(0f, 0.5f), blocker = KaraokeBlocker.THERMAL)
        sink.configure(sinkConfig(stereo16()))
        val input = pcm(frames = 500)
        val original = input.duplicate().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val expected = ByteBuffer.allocate(500 * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(500 * 2) { expected.putShort((original.get(it) * 0.5f).roundToInt().toShort()) }

        assertTrue(sink.handleBuffer(input, 0L, 1))

        assertArrayEquals(expected.array(), delegate.bytesAfter(skipBuffers = 0))
    }

    @Test
    fun `separated vocals are removed from what reaches the output`() {
        host.enable()
        sink.configure(sinkConfig(stereo16()))
        val window = layout.windowFrames
        assertTrue(sink.handleBuffer(pcm(frames = 3 * window), 0L, 1))
        sink.playToEndOfStream()
        assertFalse(sink.isEnded)
        assertEquals(0, delegate.endOfStreamCalls)

        separateEverything(checkNotNull(host.attached))
        sink.playToEndOfStream()

        assertEquals(3 * window * 4, delegate.bytesAfter(skipBuffers = 0).size)
        assertTrue(delegate.bytesAfter(skipBuffers = 0).all { it.toInt() == 0 })
        assertEquals(1, delegate.endOfStreamCalls)
    }

    @Test
    fun `the end of the track reaches the output even if the player announces it only once`() {
        host.enable()
        host.nowMs = 10_000L
        sink.configure(sinkConfig(stereo16()))
        delegate.accepting = false
        assertTrue(sink.handleBuffer(pcm(frames = 100), 0L, 1))
        sink.playToEndOfStream()
        assertEquals(0, delegate.endOfStreamCalls)

        delegate.accepting = true
        host.nowMs = 20_000L
        sink.getCurrentPositionUs(false)

        assertEquals(1, delegate.endOfStreamCalls)
        assertEquals(100 * 4, delegate.bytesAfter(skipBuffers = 0).size)
    }

    @Test
    fun `the end is announced again until the output has finished draining`() {
        delegate.endCallsNeeded = 3
        host.enable()
        sink.configure(sinkConfig(stereo16()))
        assertTrue(sink.handleBuffer(pcm(frames = 100), 0L, 1))
        host.nowMs = 5_000L

        repeat(2) {
            sink.playToEndOfStream()
            assertFalse(sink.isEnded)
        }
        sink.playToEndOfStream()

        assertEquals(3, delegate.endOfStreamCalls)
        assertTrue(sink.isEnded)
    }

    @Test
    fun `changing how far ahead to separate keeps the current stream`() {
        host.enable()
        sink.configure(sinkConfig(stereo16()))
        assertTrue(sink.handleBuffer(pcm(frames = 100), 0L, 1))
        val stream = checkNotNull(host.attached)
        val full = pcm(frames = 12 * 44_100)
        assertFalse(sink.handleBuffer(full, 0L, 1))

        host.enable(lookaheadSeconds = 15)

        assertTrue(sink.handleBuffer(full, 0L, 1))
        assertSame(stream, host.attached)
        assertNull(host.detached)
    }

    @Test
    fun `a model with another window length keeps the current stream`() {
        sink.configure(sinkConfig(stereo16()))
        assertTrue(sink.handleBuffer(pcm(frames = 8), 0L, 1))
        host.enable()
        val first = pcm(frames = 300, seed = 2)
        val second = pcm(frames = 200, seed = 7)
        val expected = first.toBytes() + second.toBytes()
        assertTrue(sink.handleBuffer(first, 0L, 1))
        val stream = host.attached

        host.enable(KaraokeModelSpec("long", File("long.pte"), layout.copy(frames = 4_097), File("runtime")))
        assertTrue(sink.handleBuffer(second, 0L, 1))

        assertSame(stream, host.attached)
        assertNull(host.detached)
        assertArrayEquals(expected, delegate.bytesAfter(skipBuffers = 1))
    }

    @Test
    fun `a block the output refuses is offered again unchanged`() {
        sink.configure(sinkConfig(stereo16()))
        assertTrue(sink.handleBuffer(pcm(frames = 8), 0L, 1))
        host.enable()
        delegate.accepting = false
        val input = pcm(frames = 200, seed = 3)
        val expected = input.toBytes()

        assertTrue(sink.handleBuffer(input, 0L, 1))
        assertTrue(sink.hasPendingData())
        delegate.accepting = true
        sink.getCurrentPositionUs(false)

        assertSame(delegate.buffers[1], delegate.buffers[2])
        assertArrayEquals(expected, delegate.bytesAfter(skipBuffers = 1))
    }

    @Test
    fun `turning karaoke off plays out the buffered audio before going back to direct output`() {
        sink.configure(sinkConfig(stereo16()))
        assertTrue(sink.handleBuffer(pcm(frames = 8), 0L, 1))
        host.enable()
        delegate.accepting = false
        assertTrue(sink.handleBuffer(pcm(frames = 300, seed = 2), 0L, 1))

        host.snapshot = KaraokeRuntimeSnapshot()
        val next = pcm(frames = 16, seed = 9)
        assertFalse(sink.handleBuffer(next, 0L, 1))
        delegate.accepting = true
        assertTrue(sink.handleBuffer(next, 0L, 1))

        assertSame(next, delegate.buffers.last())
        assertEquals(host.attached, host.detached)
    }

    @Test
    fun `a seek drops buffered audio and holds for the new position`() {
        host.enable()
        host.nowMs = 10_000L
        sink.configure(sinkConfig(stereo16()))
        delegate.accepting = false
        assertTrue(sink.handleBuffer(pcm(frames = 400), 0L, 1))

        sink.flush()
        delegate.accepting = true

        assertEquals(1, delegate.flushCalls)
        assertFalse(sink.hasPendingData())
        assertTrue(sink.handleBuffer(pcm(frames = 100, seed = 4), 30_000_000L, 1))
        assertTrue(delegate.accepted.isEmpty())
    }

    @Test
    fun `a format change waits until the audio in the old format has played`() {
        sink.configure(sinkConfig(stereo16()))
        assertTrue(sink.handleBuffer(pcm(frames = 8), 0L, 1))
        host.enable()
        delegate.accepting = false
        assertTrue(sink.handleBuffer(pcm(frames = 200), 0L, 1))

        sink.configure(sinkConfig(stereo16(sampleRate = 48_000)))
        assertEquals(1, delegate.configured.size)
        val next = pcm(frames = 32, seed = 6)
        assertFalse(sink.handleBuffer(next, 0L, 1))

        delegate.accepting = true
        assertTrue(sink.handleBuffer(next, 0L, 1))

        assertEquals(listOf(44_100, 48_000), delegate.configured)
        assertFalse(next.hasRemaining())
    }

    @Test
    fun `the last buffered frames can rejoin separation while waiting for the output`() {
        host.snapshot = KaraokeRuntimeSnapshot(enabled = true, gains = MixGains(0f, 0f), model = model)
        sink.configure(sinkConfig(stereo16()))
        delegate.accepting = false
        assertTrue(sink.handleBuffer(pcm(3_072), 0L, 1))
        val pending = delegate.buffers.single()
        host.snapshot = KaraokeRuntimeSnapshot(enabled = true, gains = MixGains(1f, 0f), model = model)
        sink.playToEndOfStream()
        val working = checkNotNull(host.attached)
        working.useModel(model, layout.windowFrames)
        separateEverything(working)
        delegate.accepting = true
        assertTrue(sink.isEnded)
        assertSame(pending, delegate.buffers[2])
        assertEquals(3_072 * 4, delegate.bytesAfter(0).size)
        assertArrayEquals(ByteArray(1_024 * 4), delegate.accepted.first())
        assertTrue(delegate.accepted.last().any { it != 0.toByte() })
        assertFalse(working.progress().starved)
    }

    @Test
    fun `the old format can end before the first buffer in a new format`() {
        host.snapshot = KaraokeRuntimeSnapshot(enabled = true, gains = MixGains(0f, 0f))
        sink.configure(sinkConfig(stereo16()))
        delegate.accepting = false
        assertTrue(sink.handleBuffer(pcm(64), 0L, 1))
        sink.configure(sinkConfig(stereo16(48_000)))
        sink.playToEndOfStream()
        assertFalse(sink.isEnded)
        delegate.accepting = true
        assertTrue(sink.isEnded)
        assertEquals(1, delegate.endOfStreamCalls)
        assertEquals(listOf(44_100), delegate.configured)
        assertTrue(sink.handleBuffer(pcm(16), 1_234L, 1))
        assertEquals(listOf(44_100, 48_000), delegate.configured)
        assertEquals(listOf(0L, 0L, 0L, 0L, 1_234L), delegate.times)
        assertTrue(delegate.buffers.take(4).all { it === delegate.buffers.first() })
        assertArrayEquals(ByteArray(80 * 4), delegate.bytesAfter(0))
    }

    @Test
    fun `a new configuration supersedes a queued format after the old buffer drains`() {
        host.snapshot = KaraokeRuntimeSnapshot(enabled = true, gains = MixGains(0f, 0f))
        sink.configure(sinkConfig(stereo16()))
        delegate.accepting = false
        assertTrue(sink.handleBuffer(pcm(64), 0L, 1))
        sink.configure(sinkConfig(stereo16(48_000)))
        delegate.accepting = true
        assertFalse(sink.hasPendingData())
        sink.configure(sinkConfig(stereo16(96_000)))
        assertTrue(sink.handleBuffer(pcm(16), 0L, 1))
        assertEquals(listOf(44_100, 96_000), delegate.configured)
        assertArrayEquals(ByteArray(80 * 4), delegate.bytesAfter(0))
    }

    @Test
    fun `release detaches from the worker`() {
        sink.configure(sinkConfig(stereo16()))
        assertTrue(sink.handleBuffer(pcm(frames = 8), 0L, 1))
        host.enable()
        assertTrue(sink.handleBuffer(pcm(frames = 8), 0L, 1))

        sink.release()

        assertEquals(host.attached, host.detached)
        assertEquals(1, delegate.releaseCalls)
    }

    private fun separateEverything(stream: KaraokeStream) {
        val window = layout.windowFrames
        stream.setSeparating(true)
        val scratch = ByteArray(window * 4)
        val view = ByteBuffer.wrap(scratch).order(ByteOrder.LITTLE_ENDIAN)
        val samples = FloatArray(window * MODEL_CHANNELS)
        while (true) {
            val work = stream.takeWork(scratch, window / 2) ?: return
            stream.decodeWindow(view, work, samples)
            stream.publish(work, samples)
        }
    }

    private fun stereo16(sampleRate: Int = 44_100): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setSampleRate(sampleRate)
        .setChannelCount(2)
        .setPcmEncoding(C.ENCODING_PCM_16BIT)
        .build()

    private fun pcm(frames: Int, seed: Int = 1): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames * 2) { buffer.putShort(((it * 31 + seed * 977) % 9_001 - 4_500).toShort()) }
        buffer.flip()
        return buffer
    }

    private fun ByteBuffer.toBytes(): ByteArray = ByteArray(remaining()).also { duplicate().get(it) }

    private inner class FakeHost : KaraokeSinkHost {
        var snapshot = KaraokeRuntimeSnapshot()
        var nowMs = 0L
        var attached: KaraokeStream? = null
        var detached: KaraokeStream? = null
        val formatSupport = ArrayList<Boolean>()
        val memoryShort = ArrayList<KaraokeModelSpec>()

        fun enable(
            spec: KaraokeModelSpec = model,
            lookaheadSeconds: Int = 10,
            gains: MixGains = MixGains(vocal = 0f, accompaniment = 1f),
            blocker: KaraokeBlocker? = null
        ) {
            snapshot = KaraokeRuntimeSnapshot(
                enabled = true,
                gains = gains,
                model = spec,
                blocker = blocker,
                tuning = KaraokeTuning(lookaheadSeconds = lookaheadSeconds)
            )
        }

        override fun snapshot(): KaraokeRuntimeSnapshot = snapshot
        override fun holdTimeoutMs(): Long = 1_000L
        override fun elapsedRealtimeMs(): Long = nowMs
        override fun attach(stream: KaraokeStream) {
            attached = stream
        }

        override fun detach(stream: KaraokeStream) {
            detached = stream
        }

        override fun wake() = Unit

        override fun onMemoryShort(model: KaraokeModelSpec) {
            memoryShort += model
        }

        override fun onFormatSupport(supported: Boolean) {
            formatSupport += supported
        }
    }

    private class RecordingSink : ForwardingAudioSink(mock(AudioSink::class.java)) {
        var accepting = true
        val buffers = ArrayList<ByteBuffer>()
        val times = ArrayList<Long>()
        val accepted = ArrayList<ByteArray>()
        val configured = ArrayList<Int>()
        var endCallsNeeded = 1
        var endOfStreamCalls = 0
        var flushCalls = 0
        var releaseCalls = 0
        private var acceptedBuffers = 0

        fun bytesAfter(skipBuffers: Int): ByteArray {
            val out = ByteArrayOutputStream()
            accepted.drop(skipBuffers).forEach(out::write)
            return out.toByteArray()
        }

        override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
            configured += audioSinkConfig.format.sampleRate
        }

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            buffers += buffer
            times += presentationTimeUs
            if (!accepting) return false
            accepted += ByteArray(buffer.remaining()).also(buffer::get)
            acceptedBuffers++
            return true
        }

        override fun playToEndOfStream() {
            endOfStreamCalls++
        }

        override fun hasPendingData(): Boolean = false
        override fun isEnded(): Boolean = endOfStreamCalls >= endCallsNeeded
        override fun getCurrentPositionUs(sourceEnded: Boolean): Long = 0L
        override fun flush() {
            flushCalls++
        }

        override fun release() {
            releaseCalls++
        }
    }
}
