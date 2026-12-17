package moe.ouom.neriplayer.core.player.karaoke.engine

import androidx.media3.common.C
import moe.ouom.neriplayer.core.player.karaoke.KaraokeModelSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeNpuSpec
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
    private val longLayout = layout.copy(frames = 32_769)
    private val model = KaraokeModelSpec("m", File("m.pte"), layout, File("runtime"))
    private val format = checkNotNull(KaraokePcmFormat.of(44_100, 2, C.ENCODING_PCM_16BIT))
    private val stream = KaraokeStream(format, layout.windowFrames, lookaheadFrames = 0)
    private val listener = RecordingListener()
    private val factory = FakeFactory()
    private var snapshot = wanted()
    private var clock = 0L
    private val results = FakeResults()
    private val engine = KaraokeEngine({ snapshot }, factory, listener, { results }) { clock.also { clock += 1_000_000L } }

    @Test
    fun `nothing is loaded while karaoke is not wanted`() {
        snapshot = KaraokeRuntimeSnapshot(enabled = true, model = model)
        attachWithAudio(frames = 3 * layout.windowFrames)

        assertFalse(engine.step())

        assertEquals(0, factory.created.size)
    }

    @Test
    fun `equal levels need no vocals so the model never runs`() {
        snapshot = wanted(gains = MixGains(0.5f, 0.5f))
        attachWithAudio(frames = 2 * layout.windowFrames)

        assertFalse(engine.step())
        assertEquals(0, factory.attempts)

        snapshot = wanted(gains = MixGains(0.25f, 0.5f))
        assertTrue(engine.step())
        assertEquals(1, factory.attempts)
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
    fun `songs at 44_1 and 48 kHz share one loaded model but not one layout`() {
        val trained = KaraokeStftLayout(fftSize = 256, hop = 64, bins = 128, frames = 129)
        factory.spectrumFrames = trained.frames
        snapshot = wanted(spec = model.copy(layout = trained))
        attachWithAudio(frames = 2 * trained.windowFrames)
        assertTrue(engine.step())

        val high = checkNotNull(KaraokePcmFormat.of(48_000, 2, C.ENCODING_PCM_16BIT))
        val scaled = trained.at(48_000)
        val second = KaraokeStream(high, scaled.windowFrames, lookaheadFrames = 0)
        second.offer(ByteBuffer.allocate(2 * scaled.windowFrames * high.frameBytes).order(ByteOrder.LITTLE_ENDIAN), 0L)
        engine.attachForTest(second)
        assertTrue(engine.step())

        assertEquals(listOf(trained, scaled), factory.created.single().layouts)
        assertEquals(scaled.windowFrames / 2L, second.progress().bufferedVocalFrames)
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
        factory.spectrumFrames = layout.frames * 2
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
    fun `a song heard before is replayed without loading the model`() {
        snapshot = wanted(reuse = true)
        attachWithAudio(frames = 3 * layout.windowFrames)
        while (engine.step()) Unit
        val computed = listener.windows.size
        assertEquals(computed, results.stored.size)
        clock += 60_000_000_000L
        engine.unloadIfIdle()

        stream.flush(holdForVocals = true)
        attachWithAudio(frames = 3 * layout.windowFrames)
        while (engine.step()) Unit

        assertEquals(1, factory.created.size)
        assertEquals(computed, listener.windows.size)
        assertEquals(computed, listener.reused)
        assertEquals(5 * layout.windowFrames / 2L, stream.progress().bufferedVocalFrames)
    }

    @Test
    fun `results are stored before neighbouring windows are blended into them`() {
        snapshot = wanted(reuse = true)
        factory.constant = 0.25f
        attachWithAudio(frames = 3 * layout.windowFrames)
        assertTrue(engine.step())
        factory.created.single().constant = 0.75f
        assertTrue(engine.step())

        assertTrue(results.stored.values.last().all { it == 0.75f })
    }

    @Test
    fun `with stored results the model waits until the first window is known to be new`() {
        snapshot = wanted(reuse = true)
        results.stored["other"] = FloatArray(0)
        attachWithAudio(frames = 10)
        assertFalse(engine.step())
        assertEquals(0, factory.created.size)

        offer(frames = layout.windowFrames)
        assertTrue(engine.step())

        assertEquals(1, factory.created.size)
    }

    @Test
    fun `nothing is stored when the setting is off`() {
        attachWithAudio(frames = 3 * layout.windowFrames)
        while (engine.step()) Unit

        assertTrue(results.stored.isEmpty())
    }

    @Test
    fun `a window in progress is not stored once the setting is turned off`() {
        snapshot = wanted(reuse = true)
        attachWithAudio(frames = 3 * layout.windowFrames)
        assertTrue(engine.step())
        assertEquals(1, results.stored.size)
        factory.created.single().onSeparate = { snapshot = wanted(reuse = false) }

        assertTrue(engine.step())

        assertEquals(1, results.stored.size)
        assertEquals(2, listener.windows.size)
    }

    @Test
    fun `a newly chosen model starts from the playback position at once`() {
        startWithLongWindows()
        assertTrue(engine.step())
        assertTrue(engine.step())
        val shorter = longLayout.copy(frames = 16_385)

        factory.spectrumFrames = shorter.frames
        snapshot = wanted(spec = model.copy(id = "light", layout = shorter))
        assertTrue(engine.step())

        assertEquals(shorter.windowFrames / 2L, stream.progress().bufferedVocalFrames)
        assertTrue(factory.created.first().closed)
        assertEquals(2, factory.created.size)
    }

    @Test
    fun `a model replaced while its first window runs leaves the old vocals in place`() {
        startWithLongWindows()
        assertTrue(engine.step())
        assertTrue(engine.step())
        val ready = stream.progress().bufferedVocalFrames
        val shorter = longLayout.copy(frames = 16_385)
        factory.spectrumFrames = shorter.frames
        factory.onSeparate = { snapshot = wanted(spec = model.copy(id = "other", layout = shorter)) }
        snapshot = wanted(spec = model.copy(id = "light", layout = shorter))

        assertTrue(engine.step())
        assertEquals(ready, stream.progress().bufferedVocalFrames)

        assertTrue(engine.step())
        assertEquals(shorter.windowFrames / 2L, stream.progress().bufferedVocalFrames)
    }

    @Test(timeout = 10_000)
    fun `choosing another model ends the rest taken to save power`() {
        startWithLongWindows(KaraokeTuning(overlapPercent = 50, cpuBudgetPercent = 50))
        assertTrue(engine.step())
        factory.created.single().onSeparate = {
            // 算了一分钟，按上限要再歇一分钟
            clock += 60_000_000_000L
            snapshot = wanted(spec = model.copy(id = "light", layout = longLayout))
        }

        assertTrue(engine.step())
    }

    @Test
    fun `a model that does not fit into memory is reported and not loaded`() {
        factory.hasRoom = false
        attachWithAudio(frames = 2 * layout.windowFrames)

        assertFalse(engine.step())
        assertFalse(engine.step())

        assertEquals(0, factory.attempts)
        assertEquals(listOf(model), listener.memoryShort)
        assertTrue(listener.failures.isEmpty())
        factory.hasRoom = true
        engine.forgetFailure()
        assertTrue(engine.step())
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

    @Test
    fun `moving to another processor keeps the vocals that are ready and loads the model again`() {
        val onNpu = model.copy(npu = KaraokeNpuSpec(File("m.gguf"), File("npu"), "v81", memoryMb = 470))
        snapshot = wanted(KaraokeTuning(threads = 4, overlapPercent = 50))
        stream.setLookahead(4 * layout.windowFrames)
        attachWithAudio(frames = 3 * layout.windowFrames)
        assertTrue(engine.step())
        val ready = stream.progress().bufferedVocalFrames

        snapshot = wanted(KaraokeTuning(threads = 4, overlapPercent = 50), onNpu)
        assertTrue(engine.step())

        assertTrue(stream.progress().bufferedVocalFrames > ready)
        assertEquals(listOf(4, 1), factory.created.map { it.threads })
        assertTrue(factory.created.first().closed)
    }

    private fun wanted(
        tuning: KaraokeTuning = KaraokeTuning(overlapPercent = 50),
        spec: KaraokeModelSpec = model,
        reuse: Boolean = false,
        gains: MixGains = MixGains(vocal = 0f, accompaniment = 1f)
    ) = KaraokeRuntimeSnapshot(
        enabled = true,
        gains = gains,
        model = spec,
        tuning = tuning,
        reuseResults = reuse
    )

    /** 窗口约 3 秒，和真实模型同一量级 */
    private fun startWithLongWindows(tuning: KaraokeTuning = KaraokeTuning(overlapPercent = 50)) {
        factory.spectrumFrames = longLayout.frames
        snapshot = wanted(tuning, model.copy(layout = longLayout))
        stream.setLookahead(3 * longLayout.windowFrames)
        attachWithAudio(frames = 3 * longLayout.windowFrames)
    }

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
        val memoryShort = ArrayList<KaraokeModelSpec>()
        var reused = 0

        override fun onWindow(model: KaraokeModelSpec, threads: Int, audioSeconds: Double, computeSeconds: Double) {
            windows += audioSeconds to computeSeconds
        }

        override fun onProgress(progress: KaraokeStreamProgress?, sampleRate: Int) = Unit
        override fun onLoadFailed(model: KaraokeModelSpec, error: Throwable?) {
            failures += model
        }

        override fun onReused(model: KaraokeModelSpec) {
            reused++
        }

        override fun onMemoryShort(model: KaraokeModelSpec) {
            memoryShort += model
        }

        override fun onUnloaded() = Unit
    }

    private class FakeResults : VocalResultStore {
        val stored = LinkedHashMap<String, FloatArray>()
        override val hasResults: Boolean get() = stored.isNotEmpty()

        override fun load(key: String, target: FloatArray, frames: Int): Boolean {
            stored[key]?.copyInto(target) ?: return false
            return true
        }

        override fun save(key: String, samples: FloatArray, frames: Int, stillWanted: () -> Boolean) {
            if (stillWanted()) stored[key] = samples.copyOf(frames * MODEL_CHANNELS)
        }
    }

    private class FakeSeparator(private val spectrumFrames: Int, val threads: Int) : VocalSeparator {
        val layouts = ArrayList<KaraokeStftLayout>()
        var closed = false
        var constant: Float? = null
        var onSeparate: () -> Unit = {}

        override fun useLayout(layout: KaraokeStftLayout): Boolean {
            if (layout != layouts.lastOrNull()) layouts += layout
            return layout.frames == spectrumFrames
        }

        override fun separate(input: FloatArray, validFrames: Int, output: FloatArray) {
            onSeparate()
            constant?.let(output::fill) ?: input.copyInto(output)
        }

        override fun close() {
            closed = true
        }
    }

    private inner class FakeFactory : VocalSeparatorFactory {
        val created = ArrayList<FakeSeparator>()
        var attempts = 0
        var failing = false
        var spectrumFrames = layout.frames
        var constant: Float? = null
        var hasRoom = true
        var onSeparate: () -> Unit = {}

        override fun hasRoomFor(model: KaraokeModelSpec): Boolean = hasRoom

        override fun create(model: KaraokeModelSpec, threads: Int): VocalSeparator? {
            attempts++
            if (failing) return null
            return FakeSeparator(spectrumFrames, threads).also(created::add).also {
                it.constant = constant
                it.onSeparate = onSeparate
            }
        }
    }
}
