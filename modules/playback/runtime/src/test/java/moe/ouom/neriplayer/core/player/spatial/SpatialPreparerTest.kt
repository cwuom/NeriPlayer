package moe.ouom.neriplayer.core.player.spatial

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class SpatialPreparerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val store by lazy { SpatialMapStore(File(folder.root, "maps")) }
    private val builders = mutableListOf<RecordingBuilder>()
    private var frames = 40_000
    private var fetched = 0
    private var failure: IOException? = null
    private var whilePlacing: () -> Unit = {}
    private val told = mutableListOf<String>()

    @Test
    fun `left and right of the whole song reach the analysis`() = runTest {
        for (sampleRate in listOf(44_100, 192_000)) {
            assertTrue(preparer(sampleRate).prepare("song$sampleRate", MODEL) { audio() })
            val built = builders.last()
            assertEquals(sampleRate, built.sampleRate)
            assertArrayEquals(FloatArray(frames, ::left), built.left, 1e-6f)
            assertArrayEquals(FloatArray(frames) { -left(it) / 2 }, built.right, 1e-6f)
            assertTrue(built.closed)
        }
        assertArrayEquals(MAP, store.read("song44100"))
    }

    /** 降到模型要的采样率是分析那一层的事，这里一帧都不能少 */
    @Test
    fun `a song with a high sample rate reaches the analysis whole`() = runTest {
        frames = 80_001
        assertTrue(preparer(96_000).prepare("song", MODEL) { audio() })
        val built = builders.single()
        assertEquals(96_000, built.sampleRate)
        assertEquals("the last odd frame counts", 80_001, built.left.size)
        assertEquals(built.left.size, built.right.size)
        assertEquals(left(40_100), built.left[40_100], 1e-6f)
    }

    @Test
    fun `a song with a result is not fetched again`() = runTest {
        store.write("song", MAP)
        assertTrue(preparer().prepare("song", MODEL) { audio() })
        assertEquals(0, fetched)
    }

    @Test
    fun `a song asked for twice at once is worked out once, and told once`() = runTest {
        val preparer = preparer()
        val both = List(2) { async { preparer.prepare("song", MODEL) { audio() } } }
        assertEquals(listOf(true, true), both.awaitAll())
        assertEquals(1, builders.size)
        assertEquals("the second one waits for the first download", 1, fetched)
        assertEquals(listOf("song"), told)
    }

    @Test
    fun `without audio or without sound there is no result`() = runTest {
        assertFalse(preparer().prepare("song", MODEL) { null })
        frames = 0
        assertFalse(preparer().prepare("song", MODEL) { audio() })
        assertNull(store.read("song"))
        assertTrue(builders.single().closed)
    }

    @Test
    fun `errors are passed on and nothing stays open`() = runTest {
        failure = IOException("full")
        val error = runCatching { preparer().prepare("song", MODEL) { audio() } }.exceptionOrNull()
        assertEquals("full", error?.message)
        assertTrue(builders.single().closed)
    }

    @Test
    fun `cancelling reaches the analysis while it places the song`() = runTest {
        lateinit var work: Job
        whilePlacing = { work.cancel() }
        val ready = CompletableDeferred<Boolean>()
        work = launch { ready.complete(preparer().prepare("song", MODEL) { audio() }) }
        work.join()
        assertFalse(ready.isCompleted)
        assertEquals(listOf(false), builders.single().asked)
        assertNull("half a song is not kept", store.read("song"))
        assertTrue(builders.single().closed)
    }

    private fun TestScope.preparer(rate: Int = 44_100) =
        SpatialPreparer(store, Songs(rate), StandardTestDispatcher(testScheduler), { MODEL }, { told += it }) { sampleRate, model ->
            assertSame(MODEL, model)
            RecordingBuilder(sampleRate).also(builders::add)
        }

    private fun audio(): TrackAudio {
        fetched++
        return TrackAudio.Local("/music")
    }

    private fun left(frame: Int): Float = frame % 1_000 / 2_000f

    /** 左声道是锯齿，右声道是它的一半、反相 */
    private inner class Songs(private val rate: Int) : SongListener {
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

    private inner class RecordingBuilder(val sampleRate: Int) : SpatialMapBuilder {
        var left = FloatArray(0)
        var right = FloatArray(0)
        val asked = mutableListOf<Boolean>()
        var closed = false

        override fun push(left: FloatArray, right: FloatArray, frames: Int) {
            failure?.let { throw it }
            this.left += left.copyOf(frames)
            this.right += right.copyOf(frames)
        }

        override fun finish(mayContinue: () -> Boolean): ByteArray? {
            whilePlacing()
            asked += mayContinue()
            return if (left.isEmpty() || !asked.last()) null else MAP
        }

        override fun close() {
            closed = true
        }
    }

    private companion object {
        val MAP = byteArrayOf(7, 8, 9)
        val MODEL = byteArrayOf(1)
    }
}
