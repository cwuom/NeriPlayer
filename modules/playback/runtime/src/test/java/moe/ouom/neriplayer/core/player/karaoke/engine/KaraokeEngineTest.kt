package moe.ouom.neriplayer.core.player.karaoke.engine

import androidx.media3.common.C
import moe.ouom.neriplayer.core.player.karaoke.KaraokeModelSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeRuntimeSnapshot
import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class KaraokeEngineTest {
    private val layout = KaraokeStftLayout(fftSize = 16, hop = 4, bins = 8, frames = 2_049)
    private val model = KaraokeModelSpec("m", File("m.pte"), layout, File("runtime"))
    private val format = checkNotNull(KaraokePcmFormat.of(44_100, 2, C.ENCODING_PCM_16BIT))
    private val stream = KaraokeStream(format, layout.windowFrames, lookaheadFrames = 0)
    private val listener = RecordingListener()
    private val factory = FakeFactory()
    private var snapshot = wanted()
    private var clock = 0L
    private val engine = KaraokeEngine({ snapshot }, factory, listener) { clock.also { clock += 1_000_000L } }

    @Test
    fun `nothing is loaded while karaoke is not wanted`() {
        snapshot = KaraokeRuntimeSnapshot(enabled = true, model = model)
        attachWithAudio(frames = 3 * layout.windowFrames)

        assertFalse(engine.step())

        assertEquals(0, factory.created.size)
    }

    @Test
    fun `each step separates one window and reports its speed`() {
        attachWithAudio(frames = 3 * layout.windowFrames)

        assertTrue(engine.step())

        assertEquals(1, factory.created.size)
        assertEquals(layout.windowFrames / 2L, stream.progress().bufferedVocalFrames)
        assertEquals(1, listener.windows.size)
        assertEquals(layout.windowFrames / 2.0 / 44_100, listener.windows.single().first, 1e-9)
        assertEquals(0.001, listener.windows.single().second, 1e-9)
        while (engine.step()) Unit
        assertEquals(1, factory.created.size)
        assertEquals(5 * layout.windowFrames / 2L, stream.progress().bufferedVocalFrames)
    }

    @Test
    fun `the overlap setting decides how far each window advances`() {
        snapshot = wanted(KaraokeTuning(overlapPercent = 25))
        attachWithAudio(frames = 3 * layout.windowFrames)

        assertTrue(engine.step())

        assertEquals(hopFramesFor(layout.windowFrames, 25).toLong(), stream.progress().bufferedVocalFrames)
        assertEquals(6_144, hopFramesFor(8_192, 25))
        assertEquals(4_096, hopFramesFor(8_192, 80))
        assertEquals(8_192, hopFramesFor(8_192, 0))
    }

    @Test
    fun `changing the thread count reloads the model`() {
        attachWithAudio(frames = 4 * layout.windowFrames)
        assertTrue(engine.step())

        snapshot = wanted(KaraokeTuning(threads = 4, overlapPercent = 50))
        assertTrue(engine.step())

        assertEquals(listOf(2, 4), factory.created.map { it.threads })
        assertTrue(factory.created.first().closed)
    }

    @Test
    fun `a model that fails to load is reported once and not retried until told`() {
        factory.failing = true
        attachWithAudio(frames = 2 * layout.windowFrames)

        assertFalse(engine.step())
        assertFalse(engine.step())
        assertEquals(1, factory.attempts)
        assertEquals(listOf(model), listener.failures)

        factory.failing = false
        engine.forgetFailure()
        assertTrue(engine.step())
    }

    @Test
    fun `a model built for another window size is not used`() {
        factory.windowFrames = layout.windowFrames * 2
        attachWithAudio(frames = 2 * layout.windowFrames)

        assertFalse(engine.step())

        assertEquals(0L, stream.progress().bufferedVocalFrames)
        assertEquals(listOf(model), listener.failures)
        assertTrue(factory.created.single().closed)
    }

    @Test
    fun `the model is loaded while the first window is still being buffered`() {
        attachWithAudio(frames = 10)

        assertFalse(engine.step())

        assertEquals(1, factory.created.size)
    }

    @Test
    fun `a model unloaded while idle is loaded again only when there is a window to separate`() {
        attachWithAudio(frames = 2 * layout.windowFrames)
        while (engine.step()) Unit
        clock += 60_000_000_000L
        engine.unloadIfIdle()
        assertTrue(factory.created.single().closed)

        repeat(3) { assertFalse(engine.step()) }
        assertEquals(1, factory.created.size)

        offer(frames = 2 * layout.windowFrames)
        assertTrue(engine.step())
        assertEquals(2, factory.created.size)
    }

    @Test
    fun `silence is boosted no further than the floor and loud audio is brought to the target`() {
        assertEquals(100f, loudnessGain(FloatArray(8), validFrames = 4), 1e-3f)
        assertEquals(0.2f, loudnessGain(FloatArray(8) { 0.5f }, validFrames = 4), 1e-6f)
        // 结尾补的零不参与计算
        val padded = FloatArray(16).also { it.fill(0.5f, 0, 4) }
        assertEquals(0.2f, loudnessGain(padded, validFrames = 2), 1e-6f)
        assertEquals(100f, loudnessGain(padded, validFrames = 0), 1e-3f)
    }

    private fun wanted(tuning: KaraokeTuning = KaraokeTuning(overlapPercent = 50)) = KaraokeRuntimeSnapshot(
        enabled = true,
        gains = MixGains(vocal = 0f, accompaniment = 1f),
        model = model,
        tuning = tuning
    )

    private fun attachWithAudio(frames: Int) {
        offer(frames)
        engine.attachForTest(stream)
    }

    private fun offer(frames: Int) {
        val buffer = ByteBuffer.allocate(frames * format.frameBytes).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames * 2) { buffer.putShort((it % 1_000).toShort()) }
        buffer.flip()
        stream.offer(buffer, 0L)
    }

    private class RecordingListener : KaraokeEngineListener {
        val windows = ArrayList<Pair<Double, Double>>()
        val failures = ArrayList<KaraokeModelSpec>()

        override fun onWindow(model: KaraokeModelSpec, threads: Int, audioSeconds: Double, computeSeconds: Double) {
            windows += audioSeconds to computeSeconds
        }

        override fun onProgress(progress: KaraokeStreamProgress?, sampleRate: Int) = Unit
        override fun onLoadFailed(model: KaraokeModelSpec, error: Throwable?) {
            failures += model
        }

        override fun onUnloaded() = Unit
    }

    private class FakeSeparator(override val windowFrames: Int, val threads: Int) : VocalSeparator {
        var closed = false

        override fun separate(input: FloatArray, validFrames: Int, output: FloatArray) {
            input.copyInto(output)
        }

        override fun close() {
            closed = true
        }
    }

    private inner class FakeFactory : VocalSeparatorFactory {
        val created = ArrayList<FakeSeparator>()
        var attempts = 0
        var failing = false
        var windowFrames = layout.windowFrames

        override fun create(model: KaraokeModelSpec, threads: Int): VocalSeparator? {
            attempts++
            if (failing) return null
            return FakeSeparator(windowFrames, threads).also(created::add)
        }
    }
}
