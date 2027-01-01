package moe.ouom.neriplayer.core.player.karaoke.engine

import androidx.media3.common.C
import moe.ouom.neriplayer.core.player.karaoke.KaraokeAcceleratorSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeModelSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeRuntimeSnapshot
import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeDimensityCatalog
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeNpuCatalog
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeDeviceProfile
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeBlocker
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class KaraokeEngineTest {
    private val layout = KaraokeStftLayout(fftSize = 16, hop = 4, bins = 8, frames = 2_049)
    private val longLayout = layout.copy(frames = 32_769)
    private val model = KaraokeModelSpec("m", File("m.pte"), layout, File("runtime"))
    private val format = checkNotNull(KaraokePcmFormat.of(44_100, 2, C.ENCODING_PCM_16BIT))
    private val compiledOnPhone = model.copy(
        accelerated = KaraokeAcceleratorSpec(
            File("m.gguf"),
            File("npu"),
            checkNotNull(KaraokeDimensityCatalog.runtimeFor(KaraokeDeviceProfile(emptyList(), 8, 8_000, "MT6991", "arm64-v8a"), sdk = 31)),
            networks = File("npu/network-a")
        )
    )
    private var signals = 0
    private val stream = KaraokeStream(format, layout.windowFrames, lookaheadFrames = 0) { signals++ }
    private val listener = RecordingListener()
    @get:Rule
    val folder = TemporaryFolder()

    private val factory = FakeFactory()
    private var snapshot = wanted()
    private var clock = 0L
    private val results = FakeResults()
    private val engine = KaraokeEngine({ snapshot }, factory, listener, { results }) { clock }

    @Test
    fun `window latency includes the cache lookup and vocals are ready before saving`() {
        snapshot = wanted(reuse = true)
        results.onLoad = { clock += 20_000_000L }
        var playable = 0L
        results.onSave = {
            playable = stream.progress().bufferedVocalFrames
            clock += 400_000_000L
        }
        attachWithAudio(frames = 2 * layout.windowFrames)

        assertTrue(engine.step())

        assertEquals(layout.windowFrames / 2L, playable)
        assertEquals(0.021, listener.windows.single().second, 1e-9)
        assertEquals(1, results.stored.size)
    }

    @Test
    fun `a seek during inference discards the stale timing and result`() {
        snapshot = wanted(reuse = true)
        attachWithAudio(frames = 3 * layout.windowFrames)
        assertTrue(engine.step())
        factory.created.single().onSeparate = { stream.flush(holdForVocals = true) }

        assertTrue(engine.step())
        assertEquals(1, listener.windows.size)
        assertEquals(1, results.stored.size)
        assertEquals(0L, stream.progress().bufferedVocalFrames)
    }

    @Test
    fun `a seek while loading a cached window cannot report a cache hit`() {
        snapshot = wanted(reuse = true)
        attachWithAudio(frames = 2 * layout.windowFrames)
        assertTrue(engine.step())
        stream.flush(holdForVocals = true)
        offer(2 * layout.windowFrames)
        results.onLoad = { stream.flush(holdForVocals = true) }
        assertTrue(engine.step())
        assertEquals(0, listener.reused)
    }

    @Test
    fun `a seek interrupts budget waiting while ordinary input notifications do not`() {
        checkBudgetWait { audio, _ -> audio.flush(holdForVocals = true) }
    }

    @Test
    fun `interrupting a budget wait leaves the worker able to deliver the next window`() {
        checkBudgetWait { _, thread -> thread.interrupt() }
    }

    @Test
    fun `low buffer and gain changes do not bypass a thermal budget`() {
        checkBudgetWait(limited = true) { audio, _ -> audio.flush(holdForVocals = true) }
    }

    @Test
    fun seekDuringInferenceCannotGiveTheNextWindowAnExtraThermalBudget() = checkSeekBudget(duringCompute = true)

    @Test
    fun seekDuringThrottlingCannotGiveTheNextWindowAnExtraThermalBudget() = checkSeekBudget(duringCompute = false)

    private fun checkSeekBudget(duringCompute: Boolean) {
        snapshot = wanted(KaraokeTuning(cpuBudgetPercent = 50), reuse = true, limited = true)
        engine.attachForTest(stream)
        assertFalse(engine.step())
        val separator = factory.created.single()
        val measured = CountDownLatch(1)
        listener.measured = measured::countDown
        separator.onSeparate = {
            clock += 1_000_000_000L
            if (duringCompute) stream.flush(holdForVocals = true)
        }
        offer(layout.windowFrames)
        val first = FutureTask { engine.step() }
        val worker = Thread(first).apply { start() }
        try {
            if (!duringCompute) {
                assertTrue(measured.await(2, TimeUnit.SECONDS))
                stream.flush(holdForVocals = true)
                engine.wake()
            }
            assertTrue(first.get(2, TimeUnit.SECONDS))
            assertEquals(if (duringCompute) 0 else 1, listener.windows.size)
            results.stored.clear()
            val read = CountDownLatch(1)
            val computed = CountDownLatch(1)
            results.onLoad = read::countDown
            separator.onSeparate = computed::countDown
            offer(layout.windowFrames)
            val second = FutureTask { engine.step() }
            val next = Thread(second).apply { start() }
            try {
                assertTrue(read.await(2, TimeUnit.SECONDS))
                assertFalse(computed.await(80, TimeUnit.MILLISECONDS))
                next.interrupt()
                assertFalse(computed.await(80, TimeUnit.MILLISECONDS))
                clock += 1_000_000_000L
                engine.wake()
                assertTrue(computed.await(2, TimeUnit.SECONDS))
                assertTrue(second.get(2, TimeUnit.SECONDS))
                assertEquals(0.0, listener.windows.last().second, 1e-9)
            } finally {
                engine.detach(stream)
                next.join(3_000)
            }
        } finally {
            engine.detach(stream)
            worker.join(3_000)
        }
    }

    @Test
    fun `a thermal block while loading an old cached window prevents fresh inference`() {
        snapshot = wanted(reuse = true)
        results.onLoad = {
            snapshot = KaraokeRuntimeSnapshot(true, MixGains(0f, 1f), model, blocker = KaraokeBlocker.THERMAL)
        }
        attachWithAudio(frames = 2 * layout.windowFrames)
        assertTrue(engine.step())
        assertTrue(factory.created.isEmpty())
        assertTrue(listener.windows.isEmpty())
        assertEquals(0L, stream.progress().bufferedVocalFrames)
    }

    private fun checkBudgetWait(limited: Boolean = false, cancel: (KaraokeStream, Thread) -> Unit) {
        val longer = if (limited) layout else layout.copy(fftSize = 256, hop = 96)
        val spec = model.copy(layout = longer)
        val tuning = KaraokeTuning(overlapPercent = 6, cpuBudgetPercent = if (limited) 50 else 25)
        snapshot = wanted(tuning, spec, limited = limited)
        val measured = CountDownLatch(1)
        listener.measured = measured::countDown
        factory.separationNanos = 1_000_000_000L
        val worker = KaraokeEngine({ snapshot }, factory, listener, { results }) { System.nanoTime() + clock }
        val audio = KaraokeStream(format, longer.windowFrames, lookaheadFrames = 0, onWorkChanged = worker::wake)
        audio.offer(ByteBuffer.allocate(longer.windowFrames * format.frameBytes), 0L)
        worker.attachForTest(audio)
        val task = FutureTask {
            val first = worker.step()
            snapshot = wanted(spec = model.copy(layout = longer))
            audio.flush(holdForVocals = true)
            audio.offer(ByteBuffer.allocate(longer.windowFrames * format.frameBytes), 0L)
            first && worker.step() && audio.progress().bufferedVocalFrames > 0L
        }
        val thread = Thread(task)
        thread.start()
        try {
            assertTrue(measured.await(2, TimeUnit.SECONDS))
            if (limited) {
                snapshot = KaraokeRuntimeSnapshot(true, MixGains(0.25f, 1f), spec, tuning, powerLimited = true)
            }
            worker.wake()
            thread.join(50)
            assertFalse(task.isDone)
            cancel(audio, thread)
            assertTrue(task.get(800, TimeUnit.MILLISECONDS))
        } finally {
            worker.detach(audio)
            thread.join(4_000)
        }
    }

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
        drainWindows()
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
        drainWindows()
        assertTrue(engine.holdsModel)
        clock += 60_000_000_000L
        engine.unloadIfIdle()
        assertTrue(factory.created.single().closed)
        assertFalse("others may use the accelerator now, although separation is still switched on", engine.holdsModel)

        repeat(3) { assertFalse(engine.step()) }
        assertEquals(1, factory.created.size)

        offer(frames = 2 * layout.windowFrames)
        assertTrue(engine.step())
        assertEquals(2, factory.created.size)
    }

    @Test
    fun `the idle worker frees its windows until the next input is ready`() {
        attachWithAudio(frames = 2 * layout.windowFrames)
        drainWindows()
        assertTrue(engine.retainedWindowBytes > 0)
        assertTrue(engine.idleWaitMs() > 0)
        repeat(90) {
            clock += 500_000_000L
            assertFalse(engine.step())
            engine.unloadIfIdle()
        }

        assertEquals(0, engine.retainedWindowBytes)
        assertFalse(engine.step())
        assertEquals(0, engine.retainedWindowBytes)
        assertEquals(0L, engine.idleWaitMs())

        offer(frames = layout.windowFrames)
        assertTrue(engine.step())
        assertTrue(engine.retainedWindowBytes > 0)
        assertTrue(engine.idleWaitMs() > 0)
    }

    @Test
    fun `resuming a parked stream updates its remaining vocals and reports the final drain`() {
        val frames = 4 * layout.windowFrames + 137
        attachWithAudio(frames)
        stream.markEnded()
        drainWindows()
        clock += 60_000_000_000L
        engine.unloadIfIdle()
        assertEquals(0L, engine.idleWaitMs())
        assertEquals(frames.toLong(), listener.buffered)
        val target = KaraokeMixTarget(wet = true, gains = snapshot.gains, holdTimeoutMs = 0)
        signals = 0
        val updates = mutableListOf<Long>()
        while (!stream.isDrained) {
            checkNotNull(stream.nextOutput(target, nowMs = 60_000))
            stream.commitOutput()
            if (signals == 0) continue
            signals = 0
            assertFalse(engine.step())
            updates += listener.buffered
        }
        assertTrue(updates.size in 2..3)
        assertTrue(updates.first() in 1L until frames.toLong())
        assertEquals(0L, updates.last())
        assertEquals(0, engine.retainedWindowBytes)
        assertEquals(1, factory.created.size)
        assertEquals(0L, engine.idleWaitMs())
    }

    @Test
    fun `cached playback can free its windows without a loaded model`() {
        snapshot = wanted(reuse = true)
        attachWithAudio(frames = 2 * layout.windowFrames)
        drainWindows()
        clock += 60_000_000_000L
        engine.unloadIfIdle()
        stream.flush(holdForVocals = true)
        attachWithAudio(frames = 2 * layout.windowFrames)
        drainWindows()
        assertTrue(listener.reused > 0)
        assertEquals(1, factory.created.size)
        engine.detach(stream)
        engine.unloadIfIdle()
        assertTrue(engine.idleWaitMs() > 0)

        clock += 60_000_000_000L
        engine.unloadIfIdle()
        assertEquals(0, engine.retainedWindowBytes)
        assertEquals(0L, engine.idleWaitMs())
    }

    @Test
    fun `an idle worker wakes for a final window shorter than the model input`() {
        var signals = 0
        val short = KaraokeStream(format, layout.windowFrames, 0) { signals++ }
        engine.attachForTest(short)
        assertFalse(engine.step())
        clock += 60_000_000_000L
        engine.unloadIfIdle()
        assertEquals(0L, engine.idleWaitMs())
        assertEquals(0, engine.retainedWindowBytes)
        short.offer(ByteBuffer.allocate(200 * format.frameBytes), 0L)
        val beforeEnd = signals
        short.markEnded()
        assertTrue(signals > beforeEnd)
        assertTrue(engine.step())
        assertEquals(200L, short.progress().bufferedVocalFrames)
    }

    @Test
    fun `a failed idle release cannot escape or close the same handle twice`() {
        attachWithAudio(frames = 2 * layout.windowFrames)
        drainWindows()
        var releases = 0
        factory.created.single().onClose = {
            releases++
            error("module release failed")
        }
        clock += 60_000_000_000L

        engine.unloadIfIdle()
        engine.unloadIfIdle()
        assertFalse(engine.step())
        offer(frames = 2 * layout.windowFrames)
        assertTrue(engine.step())
        assertEquals(1, releases)
        assertEquals(2, factory.created.size)
        assertTrue(listener.failures.isEmpty())
    }

    @Test
    fun `a missing release symbol does not prevent a thread change`() {
        attachWithAudio(frames = 3 * layout.windowFrames)
        assertTrue(engine.step())
        factory.created.single().onClose = { throw UnsatisfiedLinkError("release") }

        snapshot = wanted(KaraokeTuning(threads = 3, overlapPercent = 50))
        assertTrue(engine.step())
        assertTrue(factory.created.first().closed)
        assertEquals(3, factory.created.last().threads)
        assertTrue(listener.failures.isEmpty())
    }

    @Test
    fun `a song heard before is replayed without loading the model`() {
        snapshot = wanted(reuse = true)
        attachWithAudio(frames = 3 * layout.windowFrames)
        drainWindows()
        val computed = listener.windows.size
        assertEquals(computed, results.stored.size)
        clock += 60_000_000_000L
        engine.unloadIfIdle()

        stream.flush(holdForVocals = true)
        attachWithAudio(frames = 3 * layout.windowFrames)
        drainWindows()

        assertEquals(1, factory.created.size)
        assertEquals(computed, listener.windows.size)
        assertEquals(computed, listener.reused)
        assertEquals(5 * layout.windowFrames / 2L, stream.progress().bufferedVocalFrames)
    }

    @Test
    fun `stored results do not include the neighbouring window blend`() {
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
        drainWindows()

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
    fun `running out of memory while separating turns the model off instead of crashing`() {
        attachWithAudio(frames = 3 * layout.windowFrames)
        assertTrue(engine.stepOrDisableModel())
        factory.created.single().onSeparate = { throw OutOfMemoryError("test") }

        assertFalse(engine.stepOrDisableModel())
        assertFalse(engine.stepOrDisableModel())

        assertTrue(factory.created.single().closed)
        assertEquals(1, factory.attempts)
        assertEquals(listOf(model), listener.memoryShort)
        assertTrue(listener.failures.isEmpty())
    }

    @Test
    fun `running out of memory while loading leaves the model chosen meanwhile alone`() {
        val (loading, chosen) = switchModelWhileLoading { throw OutOfMemoryError("test") }

        assertFalse(engine.stepOrDisableModel())
        assertEquals(listOf(loading), listener.memoryShort)

        factory.onCreate = {}
        assertTrue(engine.stepOrDisableModel())
        assertEquals(chosen, snapshot.model)
        assertEquals(listOf(loading), listener.memoryShort)
    }

    @Test
    fun `a crash while loading turns off the loading model and not the one chosen meanwhile`() {
        val (loading, _) = switchModelWhileLoading { throw IllegalStateException("test") }

        assertFalse(engine.stepOrDisableModel())
        assertEquals(listOf(loading), listener.failures)

        factory.onCreate = {}
        assertTrue(engine.stepOrDisableModel())
        assertEquals(listOf(loading), listener.failures)
    }

    /** 已经载入一个模型后换第二个，载入第二个的途中又选了第三个 */
    private fun switchModelWhileLoading(fail: () -> Unit): Pair<KaraokeModelSpec, KaraokeModelSpec> {
        attachWithAudio(frames = 4 * layout.windowFrames)
        assertTrue(engine.stepOrDisableModel())
        val loading = model.copy(id = "loading")
        val chosen = model.copy(id = "chosen")
        factory.onCreate = {
            snapshot = wanted(spec = chosen)
            fail()
        }
        snapshot = wanted(spec = loading)
        return loading to chosen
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
    fun `a network that is compiled on the phone never keeps the engine waiting`() {
        val compiling = CountDownLatch(1)
        val compiled = CountDownLatch(1)
        factory.onCreate = {
            if (Thread.currentThread().name == "NeriKaraokeSetup") {
                compiling.countDown()
                assertTrue(compiled.await(5, TimeUnit.SECONDS))
            }
        }
        snapshot = wanted(spec = compiledOnPhone)
        attachWithAudio(frames = 3 * layout.windowFrames)
        assertFalse(engine.step())
        assertTrue(compiling.await(5, TimeUnit.SECONDS))
        assertFalse(engine.step())
        assertEquals(0, listener.windows.size)
        // 还要几分钟才有人声，跳转以后不用等，直接放原曲
        stream.flush(holdForVocals = true)
        offer(frames = 3 * layout.windowFrames)
        assertNotNull(stream.nextOutput(KaraokeMixTarget(wet = true, gains = MixGains(0f, 1f), holdTimeoutMs = 1_000L), 0L))

        // 等不及了换回 CPU：马上就能用，编译完的网络没人要，直接关掉
        snapshot = wanted()
        assertTrue(engine.step())
        assertEquals(1, listener.windows.size)
        compiled.countDown()
        waitUntil { factory.created.size == 2 && factory.created.last().closed }
        assertFalse(factory.created.first().closed)
        waitUntil { listener.setups.get() == 1 }
        assertTrue(listener.failures.isEmpty())
    }

    @Test
    fun `setups nobody wants any more do not pile up behind the running one`() {
        val compiling = CountDownLatch(1)
        val compiled = CountDownLatch(1)
        factory.onCreate = {
            compiling.countDown()
            assertTrue(compiled.await(5, TimeUnit.SECONDS))
        }
        attachWithAudio(frames = 2 * layout.windowFrames)
        repeat(4) {
            snapshot = wanted(spec = compiledOnPhone)
            assertFalse(engine.step())
            assertTrue(compiling.await(5, TimeUnit.SECONDS))
            snapshot = KaraokeRuntimeSnapshot()
            assertFalse(engine.step())
        }
        compiled.countDown()
        waitUntil { listener.setups.get() == 1 }
        snapshot = wanted(spec = compiledOnPhone)
        waitUntil { engine.step() }

        assertEquals(2, factory.attempts)
        assertEquals(1, factory.created.count { it.closed })
    }

    @Test
    fun `memory that a dropped setup frees just after the check leads to one more try`() {
        val compiling = CountDownLatch(1)
        val compiled = CountDownLatch(1)
        factory.onCreate = {
            compiling.countDown()
            assertTrue(compiled.await(5, TimeUnit.SECONDS))
        }
        attachWithAudio(frames = 2 * layout.windowFrames)
        snapshot = wanted(spec = compiledOnPhone)
        assertFalse(engine.step())
        assertTrue(compiling.await(5, TimeUnit.SECONDS))

        // 检查时内存还被占着，报告不够之前就放掉了
        factory.hasRoom = false
        factory.onRoomAsked = {
            compiled.countDown()
            waitUntil { listener.setups.get() > 0 }
        }
        snapshot = wanted()
        assertFalse(engine.step())
        assertEquals(listOf(model), listener.memoryShort)
        assertEquals(2, listener.setups.get())

        // 还是不够就算了，不会一直试
        engine.forgetFailure()
        assertFalse(engine.step())
        assertEquals(listOf(model, model), listener.memoryShort)
        assertEquals(2, listener.setups.get())
    }

    @Test
    fun `a compiled network waits until the setup nobody wanted has been let go`() {
        val networks = folder.newFolder("network-b")
        val stored = compiledOnPhone.copy(accelerated = compiledOnPhone.accelerated?.copy(networks = networks))
        val compiling = CountDownLatch(1)
        val checked = CountDownLatch(1)
        val othersClosed = Collections.synchronizedList(ArrayList<Boolean>())
        factory.onCreate = {
            othersClosed += factory.created.all { it.closed }
            if (othersClosed.size == 1) {
                // 编译结果已经写好，核对还没有做完
                File(networks, "a.bin").writeText("network")
                compiling.countDown()
                assertTrue(checked.await(5, TimeUnit.SECONDS))
            }
        }
        attachWithAudio(frames = 4 * layout.windowFrames)
        snapshot = wanted(spec = stored)
        assertFalse(engine.step())
        assertTrue(compiling.await(5, TimeUnit.SECONDS))
        snapshot = wanted()
        assertTrue(engine.step())

        snapshot = wanted(spec = stored)
        assertFalse(engine.step())
        assertEquals(2, factory.attempts)
        checked.countDown()
        waitUntil { engine.step() }

        assertEquals(listOf(true, true, true), othersClosed.toList())
        assertEquals(1, factory.created.count { !it.closed })
    }

    @Test
    fun `a network compiled before is loaded like any other one even after another model rested`() {
        val networks = folder.newFolder("network-a")
        val stored = compiledOnPhone.copy(accelerated = compiledOnPhone.accelerated?.copy(networks = networks))
        val threads = ArrayList<String>()
        factory.onCreate = { threads += Thread.currentThread().name }
        attachWithAudio(frames = 4 * layout.windowFrames)
        snapshot = wanted()
        assertTrue(engine.step())
        clock += TimeUnit.MINUTES.toNanos(1)
        engine.unloadIfIdle()

        // 刚才休息的是 CPU 版，这个网络还没编译过，不能让推理线程等
        snapshot = wanted(spec = stored)
        waitUntil { engine.step() }
        File(networks, "a.bin").writeText("network")
        clock += TimeUnit.MINUTES.toNanos(1)
        engine.unloadIfIdle()
        assertTrue(engine.step())

        assertEquals(listOf(false, true, false), threads.map { it == "NeriKaraokeSetup" })
    }

    @Test
    fun `a compiled network takes over and its setup is not counted as computing`() {
        factory.onCreate = { clock += 120_000_000_000L }
        snapshot = wanted(KaraokeTuning(cpuBudgetPercent = 50, overlapPercent = 50), compiledOnPhone, limited = true)
        attachWithAudio(frames = 2 * layout.windowFrames)
        waitUntil { engine.step() }

        // 准备线程先交出网络，再报告做完
        waitUntil { listener.setups.get() == 1 }
        assertEquals(1, factory.attempts)
        assertEquals(0.001, listener.windows.single().second, 1e-9)
    }

    @Test
    fun `a network that cannot be set up is reported once`() {
        factory.failing = true
        snapshot = wanted(spec = compiledOnPhone)
        attachWithAudio(frames = 2 * layout.windowFrames)
        waitUntil { engine.step() || listener.failures.isNotEmpty() }
        assertFalse(engine.step())

        assertEquals(listOf(compiledOnPhone), listener.failures)
        assertEquals(1, factory.attempts)

        factory.hasRoom = false
        engine.forgetFailure()
        assertFalse(engine.step())
        assertEquals(listOf(compiledOnPhone), listener.memoryShort)
        assertEquals(1, factory.attempts)
    }

    private fun waitUntil(done: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!done()) {
            assertTrue("still waiting", System.nanoTime() < deadline)
            Thread.sleep(5)
        }
    }

    @Test
    fun `moving to another processor keeps the vocals that are ready and loads the model again`() {
        val onNpu = model.copy(accelerated = KaraokeAcceleratorSpec(File("m.gguf"), File("npu"), checkNotNull(KaraokeNpuCatalog.runtime("v81")), memoryMb = 470))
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

    private fun drainWindows() {
        repeat(32) { if (!engine.step()) return }
        error("worker did not finish the queued test windows")
    }

    private fun wanted(
        tuning: KaraokeTuning = KaraokeTuning(overlapPercent = 50),
        spec: KaraokeModelSpec = model,
        reuse: Boolean = false,
        limited: Boolean = false,
        gains: MixGains = MixGains(vocal = 0f, accompaniment = 1f)
    ) = KaraokeRuntimeSnapshot(
        enabled = true,
        gains = gains,
        model = spec,
        tuning = tuning,
        reuseResults = reuse,
        powerLimited = limited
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
        var measured: () -> Unit = {}
        val windows = ArrayList<Pair<Double, Double>>()
        val failures = ArrayList<KaraokeModelSpec>()
        val memoryShort = ArrayList<KaraokeModelSpec>()
        var reused = 0
        val setups = AtomicInteger()

        override fun onSetupEnded() {
            setups.incrementAndGet()
        }

        override fun onWindow(model: KaraokeModelSpec, threads: Int, audioSeconds: Double, computeSeconds: Double) {
            windows += audioSeconds to computeSeconds
            measured()
        }

        var buffered = 0L

        override fun onProgress(progress: KaraokeStreamProgress?, sampleRate: Int) {
            buffered = progress?.bufferedVocalFrames ?: 0L
        }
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
        var onLoad: () -> Unit = {}
        var onSave: () -> Unit = {}
        val stored = LinkedHashMap<String, FloatArray>()
        override val hasResults: Boolean get() = stored.isNotEmpty()

        override fun load(key: String, target: FloatArray, frames: Int): Boolean {
            onLoad()
            stored[key]?.copyInto(target) ?: return false
            return true
        }

        override fun save(key: String, samples: FloatArray, frames: Int, stillWanted: () -> Boolean) {
            onSave()
            if (stillWanted()) stored[key] = samples.copyOf(frames * MODEL_CHANNELS)
        }
    }

    private class FakeSeparator(private val spectrumFrames: Int, override val threads: Int) : VocalSeparator {
        val layouts = ArrayList<KaraokeStftLayout>()
        var closed = false
        var onClose: () -> Unit = {}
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
            onClose()
        }
    }

    private inner class FakeFactory : VocalSeparatorFactory {
        var separationNanos = 1_000_000L
        val created = ArrayList<FakeSeparator>()
        var attempts = 0
        var failing = false
        var spectrumFrames = layout.frames
        var constant: Float? = null
        var hasRoom = true
        var onRoomAsked: () -> Unit = {}
        var onSeparate: () -> Unit = {}
        var onCreate: () -> Unit = {}

        override fun hasRoomFor(model: KaraokeModelSpec): Boolean = hasRoom.also { onRoomAsked() }

        override fun create(model: KaraokeModelSpec, threads: Int): VocalSeparator? {
            attempts++
            onCreate()
            if (failing) return null
            return FakeSeparator(spectrumFrames, threads).also(created::add).also {
                it.constant = constant
                it.onSeparate = {
                    clock += separationNanos
                    onSeparate()
                }
            }
        }
    }
}
