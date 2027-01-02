package moe.ouom.neriplayer.core.player.spatial

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.karaoke.KaraokeModelSpec
import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import moe.ouom.neriplayer.core.player.karaoke.engine.VocalSeparator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.math.abs

class SpatialPreparerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val store by lazy { SpatialMapStore(File(folder.root, "maps")) }
    private val vocals = HalfVocals()
    private val builders = mutableListOf<RecordingBuilder>()
    private var rate = 44_100
    private var frames = 40_000
    private var fetched = 0

    @Test
    fun `the whole song and its voice reach the analysis once and in step`() = runTest {
        for (sampleRate in listOf(44_100, 48_000)) {
            rate = sampleRate
            assertTrue(preparer().prepare("song$sampleRate") { audio() })
            val built = builders.last()
            assertEquals(sampleRate, built.sampleRate)
            assertEquals(frames, built.mix.size / 2)
            repeat(frames) { frame ->
                assertEquals("mix $frame", left(frame), built.mix[frame * 2], 1e-4f)
                assertEquals("voice $frame", left(frame) / 2, built.voice[frame * 2], 1e-4f)
                assertEquals("right $frame", -left(frame) / 2, built.mix[frame * 2 + 1], 1e-4f)
            }
            assertTrue(built.closed)
        }
        assertArrayEquals(MAP, (store.read("song44100") as SpatialResult.Map).data)
        assertEquals(2, vocals.closes)
    }

    @Test
    fun `a high sample rate is lowered for the model`() = runTest {
        rate = 96_000
        frames = 80_001
        assertTrue(preparer().prepare("song") { audio() })
        val built = builders.single()
        assertEquals(48_000, built.sampleRate)
        assertEquals("the last odd frame counts", 40_001, built.mix.size / 2)
        assertEquals(built.mix.size, built.voice.size)
        // 慢慢升高的那段降采样之后还是一样
        assertEquals(left(40_100), built.mix[20_050 * 2], 1e-2f)
    }

    @Test
    fun `short songs and exact window lengths are complete`() = runTest {
        val window = vocals.layout.at(44_100).windowFrames
        for (length in listOf(1, 100, window - 1, window, window + 1, window * 3)) {
            frames = length
            assertTrue(preparer().prepare("song$length") { audio() })
            assertEquals("length $length", length, builders.last().mix.size / 2)
            assertEquals("length $length", length, builders.last().voice.size / 2)
        }
    }

    @Test
    fun `a song with a result is not fetched again, also when the original should play`() = runTest {
        store.write("song", SpatialResult.KeepOriginal)
        assertTrue(preparer().prepare("song") { audio() })
        assertEquals(0, fetched)
    }

    @Test
    fun `without a model, without audio or without sound there is no result`() = runTest {
        assertFalse(preparer(open = { null }).prepare("song") { audio() })
        assertEquals(0, fetched)
        assertFalse(preparer().prepare("song") { null })
        frames = 0
        assertFalse(preparer().prepare("song") { audio() })
        assertNull(store.read("song"))
        assertEquals("the model is given back", 2, vocals.closes)
    }

    @Test
    fun `an accelerator that playback needs is left and the song starts over`() = runTest {
        var opened = 0
        val preparer = preparer(open = {
            vocals.failure = if (opened++ == 0) VocalsTakenException() else null
            OpenVocals(vocals) { vocals.closes++ }
        })
        assertTrue(preparer.prepare("song") { audio() })
        assertEquals(2, opened)
        assertEquals(2, vocals.closes)
        assertEquals(frames, builders.last().mix.size / 2)
    }

    @Test
    fun `errors are passed on and nothing stays open`() = runTest {
        vocals.failure = IOException("model")
        val error = runCatching { preparer().prepare("song") { audio() } }.exceptionOrNull()
        assertEquals("model", error?.message)
        assertEquals(1, vocals.closes)
        assertTrue(builders.single().closed)

        vocals.failure = null
        rate = 22_050
        assertTrue(runCatching { preparer().prepare("song") { audio() } }.exceptionOrNull() is IOException)
    }

    @Test
    fun `background separation gives way to playback`() {
        val opened = mutableListOf<FakeSeparator>()
        var yielding = false
        val spec = KaraokeModelSpec("small", File("model"), vocals.layout, File("runtime"))
        val separation = BackgroundVocals(spec, { yielding }) { FakeSeparator().also { opened += it } }
        val layout = vocals.layout.at(48_000)
        val data = FloatArray(layout.windowFrames * 2)
        assertEquals("nothing is loaded before it is needed", 0, opened.size)
        repeat(2) { separation.separate(layout, data, layout.windowFrames, data) }
        assertEquals(listOf(layout), opened.single().layouts)

        yielding = true
        separation.separate(layout, data, layout.windowFrames, data)
        assertEquals(listOf(true, false), opened.map { it.closed })
        assertEquals("the new one needs the layout again", listOf(layout), opened.last().layouts)
        separation.close()
        assertTrue(opened.last().closed)

        assertThrows(IOException::class.java) { BackgroundVocals(spec, { false }) { null }.separate(layout, data, 1, data) }
        assertThrows(IOException::class.java) {
            BackgroundVocals(spec, { false }) { FakeSeparator(accepts = false) }.separate(layout, data, 1, data)
        }
    }

    @Test
    fun `it is known how many threads were really used`() {
        var threads: Int? = 4
        var yielding = false
        val spec = KaraokeModelSpec("small", File("model"), vocals.layout, File("runtime"))
        val separation = BackgroundVocals(spec, { yielding }) { FakeSeparator(threads = threads) }
        val layout = vocals.layout
        val data = FloatArray(layout.windowFrames * 2)
        val seen = OpenVocals(separation, separation.threads, separation::close).threads
        assertEquals("not loaded yet", emptySet<Int>(), seen)

        separation.separate(layout, data, 1, data)
        assertEquals(setOf(4), seen)
        threads = 2
        separation.separate(layout, data, 1, data)
        assertEquals("the same one is still loaded", setOf(4), seen)
        yielding = true
        separation.separate(layout, data, 1, data)
        assertEquals("playback took another number", setOf(4, 2), seen)

        val accelerated = BackgroundVocals(spec, { false }) { FakeSeparator() }
        accelerated.separate(layout, data, 1, data)
        assertEquals(emptySet<Int>(), accelerated.threads)
    }

    private fun TestScope.preparer(
        open: suspend () -> OpenVocals? = { OpenVocals(vocals) { vocals.closes++ } }
    ) = SpatialPreparer(store, open, Songs(), StandardTestDispatcher(testScheduler)) { RecordingBuilder(it).also(builders::add) }

    private fun audio(): TrackAudio {
        fetched++
        return TrackAudio.Local("/music")
    }

    private fun left(frame: Int): Float = frame % 1_000 / 2_000f

    /** 左声道是锯齿，右声道是它的一半、反相 */
    private inner class Songs : SongListener {
        override fun <R : Any> listen(audio: TrackAudio, consumer: (Int) -> PcmConsumer<R?>, mayContinue: () -> Boolean): R? {
            val target = consumer(rate)
            var at = 0
            while (at < frames && mayContinue()) {
                val count = minOf(777, frames - at)
                val left = FloatArray(count) { left(at + it) }
                target.push(FloatArray(count) { left[it] / 4 }, FloatArray(count) { left[it] * 3 / 4 }, count)
                at += count
            }
            return target.finish()
        }
    }

    /** 人声正好是原曲的一半；补在后面的静音里也不会有声音 */
    private class HalfVocals : VocalWindows {
        override val layout = KaraokeStftLayout(fftSize = 1_024, hop = 256, bins = 512, frames = 65)
        var failure: IOException? = null
        var closes = 0

        override fun separate(layout: KaraokeStftLayout, input: FloatArray, validFrames: Int, output: FloatArray) {
            failure?.let { throw it }
            for (index in input.indices) {
                output[index] = input[index] / 2
                if (index >= validFrames * 2) check(abs(input[index]) == 0f) { "sound after the end" }
            }
        }
    }

    private class FakeSeparator(private val accepts: Boolean = true, override val threads: Int? = null) : VocalSeparator {
        val layouts = mutableListOf<KaraokeStftLayout>()
        var closed = false

        override fun useLayout(layout: KaraokeStftLayout): Boolean = accepts.also { layouts += layout }
        override fun separate(input: FloatArray, validFrames: Int, output: FloatArray) = Unit
        override fun close() {
            closed = true
        }
    }

    private class RecordingBuilder(val sampleRate: Int) : SpatialMapBuilder {
        var mix = FloatArray(0)
        var voice = FloatArray(0)
        var closed = false

        override fun push(mix: FloatArray, voice: FloatArray, offset: Int, frames: Int) {
            this.mix += mix.copyOfRange(offset * 2, (offset + frames) * 2)
            this.voice += voice.copyOfRange(offset * 2, (offset + frames) * 2)
        }

        override fun finish(): SpatialResult? = if (mix.isEmpty()) null else SpatialResult.Map(MAP)
        override fun close() {
            closed = true
        }
    }

    private companion object {
        val MAP = byteArrayOf(7, 8, 9)
    }
}
