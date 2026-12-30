package moe.ouom.neriplayer.core.player.audio.chain

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import moe.ouom.neriplayer.core.player.audio.output.PcmFormat
import moe.ouom.neriplayer.core.player.audio.output.sinkConfig
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainPlan
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainReason
import moe.ouom.neriplayer.data.model.playback.chain.AudioChainStatus
import moe.ouom.neriplayer.data.model.playback.chain.AudioNode
import moe.ouom.neriplayer.data.model.playback.chain.AudioNodeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioChainSinkTest {
    private val link = AudioChainLink()
    private val native = FakeNative()
    private val delegate = RecordingSink()
    private val background = ArrayDeque<Runnable>()
    private var usbNative = false
    private var usbAllowed = false
    private var now = 0L
    private val sink = AudioChainSink(
        delegate, link,
        usbNativeOutputActive = { usbNative },
        usbNativeAllowed = { usbAllowed },
        native = native,
        clock = { now },
        createBuilder = { AudioChainBuilder(native) { task -> background += task } }
    ).also { it.configure(sinkConfig(format())) }

    @Test
    fun `without a chain the decoder buffer itself goes through and nothing is created`() {
        val buffer = pcm()

        assertTrue(sink.handleBuffer(buffer, 0L, 1))

        assertSame(buffer, delegate.received.single())
        assertEquals(emptyList<String>(), native.log)
        assertTrue(background.isEmpty())
        assertEquals(AudioChainReason.NONE, link.status(now).reason)
    }

    @Test
    fun `a chain that is there from the start is heard from the first block`() {
        link.plan = plan(AudioNodeKind.GAIN)

        play()

        assertEquals(1, delegate.lastAdded())
        assertEquals(listOf("build 1", "create", "configure 48000x2", "install abrupt"), native.log.take(4))
        assertNull(link.status(now).reason)
    }

    @Test
    fun `a chain added while music plays is built elsewhere and faded in`() {
        play()
        link.plan = plan(AudioNodeKind.GAIN)

        play()
        assertEquals(0, delegate.lastAdded())
        assertEquals(1, background.size)
        play()
        assertEquals("asking again must not start another build", 1, background.size)

        runBackground()
        play()
        assertEquals(1, delegate.lastAdded())
        assertTrue("install smooth" in native.log)
    }

    @Test
    fun `new numbers go straight in and a new shape waits for its build`() {
        link.plan = plan(AudioNodeKind.GAIN)
        play()
        link.plan = plan(AudioNodeKind.GAIN, gain = 3f)
        play()
        assertEquals("params 3.0", native.log.last { it != "process" })

        link.plan = plan(AudioNodeKind.GAIN, AudioNodeKind.PEAK)
        play()
        assertEquals("the old chain keeps playing until the new one is ready", 1, delegate.lastAdded())
        runBackground()
        play()
        assertEquals(2, delegate.lastAdded())
        play()
        runBackground()
        assertEquals(1, native.livePrograms.size)
    }

    @Test
    fun `a second change during the fade waits for the fade to end`() {
        link.plan = plan(AudioNodeKind.GAIN)
        play()
        native.fadeBlocks = 3
        link.plan = plan(AudioNodeKind.GAIN, AudioNodeKind.PEAK)
        play()
        runBackground()
        play()
        link.plan = plan(AudioNodeKind.REVERB)
        play()
        runBackground()
        repeat(6) { play() }
        runBackground()

        assertEquals(1, delegate.lastAdded())
        assertEquals(1, native.livePrograms.size)
    }

    @Test
    fun `a build nobody wants any more is thrown away`() {
        play()
        link.plan = plan(AudioNodeKind.GAIN)
        play()
        link.plan = plan(AudioNodeKind.GAIN, AudioNodeKind.PEAK)
        runBackground()
        play()
        runBackground()
        play()
        runBackground()

        assertEquals(2, delegate.lastAdded())
        assertEquals(1, native.livePrograms.size)
    }

    @Test
    fun `a chain switched off before it is installed leaves nothing in memory`() {
        play()
        link.plan = plan(AudioNodeKind.REVERB)
        play()
        runBackground()
        assertEquals(1, native.livePrograms.size)
        link.plan = null
        play()
        runBackground()
        assertTrue(native.livePrograms.isEmpty())

        val calls = native.log.size
        repeat(3) { play() }
        assertTrue("nothing left to do for the next blocks", background.isEmpty() && native.log.size == calls)

        link.plan = plan(AudioNodeKind.REVERB)
        play()
        runBackground()
        play()
        assertEquals("switching it on again works", 1, delegate.lastAdded())
    }

    @Test
    fun `a chain switched off while it is being built is thrown away when it is done`() {
        play()
        link.plan = plan(AudioNodeKind.REVERB)
        play()
        native.duringBuild = {
            link.plan = null
            play()
        }
        runBackground()
        assertEquals(1, native.log.count { it.startsWith("build") })
        assertTrue(native.livePrograms.isEmpty())

        native.duringBuild = {}
        link.plan = plan(AudioNodeKind.REVERB)
        play()
        link.plan = null
        play()
        runBackground()
        assertEquals("not even started", 1, native.log.count { it.startsWith("build") })
    }

    @Test
    fun `a replacement nobody waits for any more is thrown away while the old chain plays`() {
        val original = plan(AudioNodeKind.GAIN)
        link.plan = original
        play()
        for (back in listOf(original, plan(AudioNodeKind.GAIN, gain = 3f))) {
            link.plan = plan(AudioNodeKind.GAIN, AudioNodeKind.REVERB)
            play()
            runBackground()
            assertEquals(2, native.livePrograms.size)
            link.plan = back
            play()
            runBackground()
            assertEquals(1, native.livePrograms.size)
        }
        assertEquals(1, delegate.lastAdded())
    }

    @Test
    fun `removing the chain fades out and then everything is gone`() {
        link.plan = plan(AudioNodeKind.GAIN)
        play()
        native.fadeBlocks = 2
        link.plan = null
        play()
        play()
        play()
        runBackground()

        assertEquals("install nothing", native.log.first { it.startsWith("install n") })
        assertTrue(native.livePrograms.isEmpty())
        assertTrue(native.liveEngines.isEmpty())
        val buffer = pcm()
        sink.handleBuffer(buffer, 0L, 1)
        assertSame(buffer, delegate.received.last())
    }

    @Test
    fun `a block the output cannot take yet is processed once`() {
        link.plan = plan(AudioNodeKind.GAIN)
        delegate.refusals = 2
        val buffer = pcm()

        assertFalse(sink.handleBuffer(buffer, 0L, 1))
        link.plan = null
        assertFalse(sink.handleBuffer(buffer, 0L, 1))
        assertEquals(0, buffer.position())
        assertTrue(sink.handleBuffer(buffer, 0L, 1))

        assertEquals(1, native.log.count { it == "process" })
        assertFalse(buffer.hasRemaining())
        assertSame(delegate.received[0], delegate.received[2])
    }

    @Test
    fun `seeking clears the tail and the same format keeps the chain`() {
        link.plan = plan(AudioNodeKind.DELAY)
        play()
        sink.configure(sinkConfig(format()))
        play()
        assertEquals(1, native.log.count { it.startsWith("build") })

        sink.flush()
        assertEquals("reset", native.log.last())

        sink.configure(sinkConfig(format(sampleRate = 96_000)))
        play()
        assertEquals("configure 96000x2", native.log.last { it.startsWith("configure") })
        assertEquals("install abrupt", native.log.last { it.startsWith("install") })
        runBackground()
        assertEquals(1, native.liveEngines.size)
        assertEquals(1, native.livePrograms.size)
    }

    @Test
    fun `usb output stays untouched unless the user allows effects there`() {
        link.plan = plan(AudioNodeKind.GAIN)
        play()
        usbNative = true
        val buffer = pcm()
        sink.handleBuffer(buffer, 0L, 1)
        assertSame(buffer, delegate.received.last())
        assertEquals(AudioChainReason.USB, link.status(now).reason)
        runBackground()
        assertTrue(native.liveEngines.isEmpty())

        usbAllowed = true
        play()
        runBackground()
        play()
        assertEquals(1, delegate.lastAdded())
        assertNull(link.status(now).reason)
    }

    @Test
    fun `offloaded audio and strange formats say why nothing happens`() {
        link.plan = plan(AudioNodeKind.GAIN)
        sink.configure(sinkConfig(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build()))
        play()
        assertEquals(AudioChainReason.OFFLOAD, link.status(now).reason)

        sink.configure(sinkConfig(format(channelCount = 12)))
        play()
        assertEquals(AudioChainReason.FORMAT, link.status(now).reason)

        now += 5_000L
        assertEquals(AudioChainReason.IDLE, link.status(now).reason)
    }

    @Test
    fun `a chain that does not fit is reported and not tried again`() {
        native.refuseBuild = true
        link.plan = plan(AudioNodeKind.REVERB)
        play()
        play()
        assertEquals(AudioChainReason.OVERLOAD, link.status(now).reason)
        assertEquals(1, native.log.count { it.startsWith("build") })

        native.refuseBuild = false
        link.plan = null
        play()
        link.plan = plan(AudioNodeKind.REVERB)
        play()
        runBackground()
        play()
        assertNull(link.status(now).reason)

        native.available = false
        native.refuseBuild = true
        sink.configure(sinkConfig(format(sampleRate = 44_100)))
        play()
        assertEquals(AudioChainReason.UNAVAILABLE, link.status(now).reason)
    }

    @Test
    fun `a replacement that does not fit leaves the original sound`() {
        link.plan = plan(AudioNodeKind.GAIN)
        play()
        native.refuseBuild = true
        link.plan = plan(AudioNodeKind.GAIN, AudioNodeKind.REVERB)
        play()
        runBackground()
        repeat(4) { play() }

        assertEquals(0, delegate.lastAdded())
        assertEquals(AudioChainReason.OVERLOAD, link.status(now).reason)
        runBackground()
        assertTrue(native.liveEngines.isEmpty())
    }

    @Test
    fun `a mod that lost its permission is silent before the new chain is ready`() {
        link.plan = shared("a" to AudioNodeKind.GAIN, "b" to AudioNodeKind.PEAK)
        play()
        assertEquals(setOf("a", "b"), link.status(now).heard)

        link.plan = shared("b" to AudioNodeKind.PEAK)
        repeat(3) { play() }
        assertEquals("a is off, b goes on", listOf(0f, 1f), native.switches)
        assertEquals("told once, not with every block", 1, native.log.count { it.startsWith("params") })
        assertEquals(1, background.size)

        runBackground()
        play()
        assertEquals(1, delegate.lastAdded())
        assertEquals(setOf("b"), link.status(now).heard)
    }

    @Test
    fun `a permission given back before the new chain is ready switches the mod on again`() {
        val both = shared("a" to AudioNodeKind.GAIN, "b" to AudioNodeKind.PEAK)
        link.plan = both
        play()
        link.plan = shared("b" to AudioNodeKind.PEAK)
        play()
        link.plan = shared("a" to AudioNodeKind.GAIN, "b" to AudioNodeKind.PEAK)
        play()
        runBackground()

        assertEquals(listOf(1f, 1f), native.switches)
        assertEquals(2, delegate.lastAdded())
        assertEquals(1, native.livePrograms.size)
    }

    @Test
    fun `background fallback keeps only the previous and next candidate alive`() {
        val builder = AudioChainBuilder(native) { task -> background += task }
        val pcm = checkNotNull(PcmFormat.from(format(sampleRate = 192_000), 2))
        val plan = shared(
            "a" to AudioNodeKind.DELAY, "b" to AudioNodeKind.GAIN, "c" to AudioNodeKind.PEAK,
            "large" to AudioNodeKind.DELAY, "large" to AudioNodeKind.DELAY, "d" to AudioNodeKind.GAIN
        )
        native.memory = 4
        assertNull(builder.poll(plan, pcm))
        background.removeFirst().run()

        assertEquals(2, native.peakPrograms)
        assertTrue(background.isEmpty())
        val result = checkNotNull(builder.poll(plan, pcm))
        assertEquals(listOf("a", "b", "c", "d"), result.chain.used.nodes.map { it.owner })
        assertEquals(setOf("large"), result.chain.left)
        builder.forget()
        builder.free(result.program)
        assertEquals(setOf(result.program), native.livePrograms.keys)
        runBackground()
        assertTrue(native.livePrograms.isEmpty())

        val fresh = builder.build(plan, pcm)
        assertEquals(4, native.livePrograms.size)
        runBackground()
        assertEquals(setOf(fresh.program), native.livePrograms.keys)
        builder.free(fresh.program)
        runBackground()
        assertTrue(native.livePrograms.isEmpty())
    }

    @Test
    fun `a mod that needs too much memory is left out and the others go on`() {
        native.memory = 2
        link.plan = shared("a" to AudioNodeKind.GAIN)
        play()
        link.plan = shared("a" to AudioNodeKind.GAIN, "b" to AudioNodeKind.DELAY, "b" to AudioNodeKind.DELAY, "c" to AudioNodeKind.PEAK)
        play()
        runBackground()
        repeat(2) { play() }
        runBackground()

        assertEquals(2, delegate.lastAdded())
        val status = link.status(now)
        assertNull(status.reason)
        assertEquals(setOf("a", "c") to setOf("b"), status.heard to status.left)
        assertEquals("the smaller tries are gone", 1, native.livePrograms.size)

        link.plan = shared("a" to AudioNodeKind.GAIN, "b" to AudioNodeKind.DELAY, "b" to AudioNodeKind.DELAY, "c" to AudioNodeKind.PEAK, gain = 3f)
        play()
        assertEquals("the numbers reach the nodes that are in", 2, native.switches.size)
        assertEquals(setOf("b"), link.status(now).left)
    }

    @Test
    fun `a mod is not called working before its chain is in`() {
        play()
        link.plan = shared("a" to AudioNodeKind.GAIN)
        play()
        assertEquals(AudioChainStatus(null), link.status(now))
        runBackground()
        play()
        assertEquals(setOf("a"), link.status(now).heard)
        link.plan = shared("a" to AudioNodeKind.GAIN, "b" to AudioNodeKind.PEAK)
        play()
        assertEquals("b is still being built", setOf("a"), link.status(now).heard)
    }

    @Test
    fun `eating the processor for five seconds switches the chain off`() {
        native.cpuPercent = 45f
        link.plan = plan(AudioNodeKind.REVERB)
        repeat(4) { play(frames = 48_000) }
        assertNull(link.status(now).reason)
        assertEquals(45f, link.status(now).cpuPercent, 0.01f)
        assertEquals(1.5f, link.status(now).reductionDb, 0f)
        repeat(5) { play(frames = 48_000) }

        assertEquals(AudioChainReason.OVERLOAD, link.status(now).reason)
        assertEquals(0, delegate.lastAdded())
    }

    @Test
    fun `a native failure hands the original block on`() {
        link.plan = plan(AudioNodeKind.GAIN)
        native.failProcess = true
        val buffer = pcm()

        assertTrue(sink.handleBuffer(buffer, 0L, 1))

        assertSame(buffer, delegate.received.last())
        assertEquals(AudioChainReason.UNAVAILABLE, link.status(now).reason)
        runBackground()
        assertTrue(native.liveEngines.isEmpty())
    }

    @Test
    fun `releasing the player frees everything, even a build that finishes later`() {
        link.plan = plan(AudioNodeKind.GAIN)
        play()
        link.plan = plan(AudioNodeKind.GAIN, AudioNodeKind.DELAY)
        play()
        sink.release()
        runBackground()

        assertTrue(native.livePrograms.isEmpty())
        assertTrue(native.liveEngines.isEmpty())
    }

    private fun play(frames: Int = 2) = assertTrue(sink.handleBuffer(pcm(frames), 0L, 1))

    private fun runBackground() {
        while (background.isNotEmpty()) background.removeFirst().run()
    }

    private fun plan(vararg kinds: AudioNodeKind, gain: Float = 0f) =
        AudioChainPlan(kinds.map { AudioNode.of(it, it.id, mapOf("gain" to gain)) })

    private fun shared(vararg nodes: Pair<String, AudioNodeKind>, gain: Float = 0f) =
        AudioChainPlan(nodes.map { (owner, kind) -> AudioNode.of(kind, kind.id, mapOf("gain" to gain), owner) })

    private fun format(sampleRate: Int = 48_000, channelCount: Int = 2): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setPcmEncoding(C.ENCODING_PCM_16BIT)
        .setChannelCount(channelCount)
        .setSampleRate(sampleRate)
        .build()

    private fun pcm(frames: Int = 2): ByteBuffer = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())

    private class RecordingSink : ForwardingAudioSink(mock(AudioSink::class.java)) {
        val received = mutableListOf<ByteBuffer>()
        var refusals = 0
        private var first = 0

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            received += buffer
            if (refusals-- > 0) return false
            first = buffer.get(buffer.position()).toInt()
            buffer.position(buffer.limit())
            return true
        }

        /** 原来的声音全是 0，每个环节加 1 */
        fun lastAdded(): Int = first
    }

    /** 只记账：每条链给每个字节加上它的环节数，过渡要走 [fadeBlocks] 块 */
    private class FakeNative : AudioChainNative {
        override var available = true
        val log = mutableListOf<String>()
        val livePrograms = mutableMapOf<Long, Int>()
        var peakPrograms = 0
        var fadeBlocks = 1
        var refuseBuild = false

        /** 一条链最多几个环节，多了就当作内存不够 */
        var memory = Int.MAX_VALUE

        /** 最近一次送来的参数里，每个环节开着没有 */
        var switches = emptyList<Float>()
        var failProcess = false
        var duringBuild = {}
        var cpuPercent = 0f
        private var nextHandle = 1L
        private val engines = mutableMapOf<Long, Engine>()
        val liveEngines get() = engines.keys
        private var frames = 0L

        private class Engine {
            var current = 0L
            var previous = 0L
            var retired = 0L
            var fading = 0

            fun retire() {
                retired = previous
                previous = 0L
            }
        }

        override fun build(layout: FloatArray, sampleRate: Int, channelCount: Int): Long {
            val nodes = layout.size / AudioChainPlan.STRIDE
            log += "build $nodes"
            duringBuild()
            if (refuseBuild || nodes > memory) return 0L
            return nextHandle++.also {
                livePrograms[it] = nodes
                peakPrograms = maxOf(peakPrograms, livePrograms.size)
            }
        }

        override fun free(program: Long) {
            checkNotNull(livePrograms.remove(program)) { "program freed twice" }
        }

        override fun create(): Long {
            log += "create"
            return nextHandle++.also { engines[it] = Engine() }
        }

        override fun release(engine: Long) {
            val gone = checkNotNull(engines.remove(engine)) { "engine released twice" }
            listOf(gone.current, gone.previous, gone.retired).filter { it != 0L }.forEach(::free)
        }

        override fun configure(engine: Long, sampleRate: Int, channelCount: Int, encoding: Int): Boolean {
            log += "configure ${sampleRate}x$channelCount"
            return true
        }

        override fun install(engine: Long, program: Long, smooth: Boolean): Boolean = with(engines.getValue(engine)) {
            if (fading > 0 || retired != 0L) return false
            log += if (program == 0L) "install nothing" else if (smooth) "install smooth" else "install abrupt"
            previous = current
            current = program
            fading = if (smooth) fadeBlocks else 0
            if (!smooth) retire()
            true
        }

        override fun takeRetired(engine: Long): Long = with(engines.getValue(engine)) { retired.also { retired = 0L } }

        override fun setParams(engine: Long, layout: FloatArray): Boolean {
            log += "params ${layout[3]}"
            switches = List(layout.size / AudioChainPlan.STRIDE) { layout[it * AudioChainPlan.STRIDE + 1] }
            return true
        }

        override fun reset(engine: Long) {
            log += "reset"
        }

        override fun process(
            engine: Long, input: ByteBuffer, inputOffset: Int, output: ByteBuffer, outputOffset: Int, size: Int
        ): Int = with(engines.getValue(engine)) {
            check(input.isDirect && output.isDirect)
            log += "process"
            if (failProcess) return -1
            val added = livePrograms[current] ?: 0
            for (index in 0 until minOf(size, 16)) output.put(outputOffset + index, (input.get(inputOffset + index) + added).toByte())
            frames += size / 4
            if (fading > 0 && --fading == 0) retire()
            val idle = current == 0L && fading == 0
            (if (idle) AUDIO_CHAIN_STATUS_IDLE else 2) or (if (retired != 0L) AUDIO_CHAIN_STATUS_RETIRED else 0)
        }

        override fun readStats(engine: Long, output: LongArray) {
            output[0] = frames
            output[1] = (frames / 48_000.0 * cpuPercent / 100.0 * 1.0e9).toLong()
            output[2] = 150L
            output[3] = 0L
            frames = 0L
        }
    }
}
