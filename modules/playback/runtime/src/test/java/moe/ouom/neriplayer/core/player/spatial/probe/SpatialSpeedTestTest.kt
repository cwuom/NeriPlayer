package moe.ouom.neriplayer.core.player.spatial.probe

import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.karaoke.KaraokeStftLayout
import moe.ouom.neriplayer.core.player.spatial.OpenVocals
import moe.ouom.neriplayer.core.player.spatial.SongListener
import moe.ouom.neriplayer.core.player.spatial.SpatialMapBuilder
import moe.ouom.neriplayer.core.player.spatial.SpatialResult
import moe.ouom.neriplayer.core.player.spatial.VocalWindows
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class SpatialSpeedTestTest {
    private var nanos = 0L
    private var closes = 0
    private var available = true
    private var passes = 0
    private var lastBlock = 0
    private var leave: (pass: Int, block: Int) -> Unit = { _, _ -> }

    @Test
    fun `every step is timed once and everything opened is closed`() = runTest {
        val speeds = measure(way(SpatialStep.PROCESSOR, threads = 2, perWindow = 3_000_000_000L), way(SpatialStep.ACCELERATOR, threads = 1, perWindow = 1_000_000_000L))

        assertEquals(listOf(SpatialStep.DECODE, SpatialStep.FEATURES, SpatialStep.PROCESSOR, SpatialStep.ACCELERATOR), speeds.map { it.step })
        assertEquals(listOf(1.0, 1.0, 4.0, 2.0), speeds.map { it.seconds })
        assertEquals("one second of music", List(4) { 1.0 }, speeds.map { it.songSeconds })
        assertEquals(2, speeds[2].threads)
        assertEquals("both models and both analyses", 4, closes)
    }

    @Test
    fun `a step that fails does not stop the others`() = runTest {
        val broken = VocalWay(SpatialStep.ACCELERATOR, 1, "m") { throw IOException("busy") }
        val speeds = measure(broken, way(SpatialStep.PROCESSOR, threads = 1, perWindow = 0L))
        assertEquals(listOf(1.0, 1.0, null, 1.0), speeds.map { it.seconds })

        available = false
        assertEquals("no decoder", listOf<Double?>(null, null), measure().map { it.seconds })
    }

    @Test
    fun `the threads that were really used are reported`() = runTest {
        val resident = way(SpatialStep.PROCESSOR, threads = 2, perWindow = 0L, used = setOf(4))
        val changed = way(SpatialStep.PROCESSOR, threads = 1, perWindow = 0L, used = setOf(4, 1))

        val speeds = measure(resident, changed).drop(2)
        assertEquals(4, speeds[0].threads)
        assertEquals("neither of the two was measured", 1 to null, speeds[1].threads to speeds[1].seconds)
        assertEquals(4, closes)
    }

    @Test
    fun `leaving the page stops in the middle of the song`() = runTest {
        val speeds = mutableListOf<SpatialSpeed>()
        lateinit var page: Job
        // 第三遍是分离人声，听到第 10 小段时离开
        leave = { pass, block -> if (pass == 3 && block == 10) page.cancel() }
        page = launch { measure(way(SpatialStep.PROCESSOR, threads = 2, perWindow = 0L), into = speeds) }
        page.join()

        assertEquals("nothing is heard after that", 10, lastBlock)
        assertEquals(listOf(SpatialStep.DECODE, SpatialStep.FEATURES), speeds.map { it.step })
        assertEquals("the model and the analysis are released", 2, closes)
    }

    private suspend fun TestScope.measure(vararg ways: VocalWay, into: MutableList<SpatialSpeed> = mutableListOf()): List<SpatialSpeed> {
        SpatialSpeedTest(Listener(), StandardTestDispatcher(testScheduler), { Builder() }, { nanos }).run(TrackAudio.Local("a"), ways.toList(), into::add)
        return into
    }

    private fun way(step: SpatialStep, threads: Int, perWindow: Long, used: Set<Int> = emptySet()) = VocalWay(step, threads, "m") {
        OpenVocals(object : VocalWindows {
            override val layout = KaraokeStftLayout()
            override fun separate(layout: KaraokeStftLayout, input: FloatArray, validFrames: Int, output: FloatArray) {
                nanos += perWindow
            }
        }, used) { closes++ }
    }

    /** 解码一秒的歌用一秒 */
    private inner class Listener : SongListener {
        override fun <R : Any> listen(audio: TrackAudio, consumer: (Int) -> PcmConsumer<R?>, mayContinue: () -> Boolean): R? {
            if (!available) return null
            nanos += 1_000_000_000L
            passes++
            val heard = consumer(44_100)
            for (block in 1..100) {
                if (!mayContinue()) return null
                heard.push(FloatArray(441), FloatArray(441), 441)
                lastBlock = block
                leave(passes, block)
            }
            return heard.finish()
        }
    }

    private inner class Builder : SpatialMapBuilder {
        override fun push(mix: FloatArray, voice: FloatArray, offset: Int, frames: Int) = Unit
        override fun finish(): SpatialResult? = null
        override fun close() {
            closes++
        }
    }
}
