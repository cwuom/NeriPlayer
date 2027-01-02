package moe.ouom.neriplayer.core.player.spatial.probe

import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.spatial.SongListener
import moe.ouom.neriplayer.core.player.spatial.SpatialMapBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SpatialSpeedTestTest {
    private var nanos = 0L
    private var closes = 0
    private var available = true
    private var passes = 0
    private var lastBlock = 0
    private var broken = 0
    private var leave: (pass: Int, block: Int) -> Unit = { _, _ -> }

    @Test
    fun `every step is timed once and everything opened is closed`() = runTest {
        val speeds = measure(1, 2, 4)

        assertEquals(listOf(SpatialStep.DECODE, SpatialStep.FEATURES) + List(3) { SpatialStep.PLACEMENT }, speeds.map { it.step })
        assertEquals("four seconds of work on one thread", listOf(1.0, 1.0, 5.0, 3.0, 2.0), speeds.map { it.seconds })
        assertEquals(listOf(1, 1, 1, 2, 4), speeds.map { it.threads })
        assertEquals("one second of music", List(5) { 1.0 }, speeds.map { it.songSeconds })
        assertEquals(3, closes)
    }

    @Test
    fun `a step that fails does not stop the others`() = runTest {
        broken = 1
        assertEquals(listOf(1.0, 1.0, null, 3.0), measure(1, 2).map { it.seconds })

        available = false
        assertEquals("no decoder", listOf<Double?>(null, null), measure().map { it.seconds })
    }

    @Test
    fun `leaving the page stops in the middle of the song`() = runTest {
        val speeds = mutableListOf<SpatialSpeed>()
        lateinit var page: Job
        // 第三遍是算摆法，听到第 10 小段时离开
        leave = { pass, block -> if (pass == 3 && block == 10) page.cancel() }
        page = launch { measure(2, into = speeds) }
        page.join()

        assertEquals("nothing is heard after that", 10, lastBlock)
        assertEquals(listOf(SpatialStep.DECODE, SpatialStep.FEATURES), speeds.map { it.step })
        assertEquals("the analysis is released", 1, closes)
    }

    private suspend fun TestScope.measure(vararg threads: Int, into: MutableList<SpatialSpeed> = mutableListOf()): List<SpatialSpeed> {
        val test = SpatialSpeedTest(Listener(), StandardTestDispatcher(testScheduler), { _, lanes -> Builder(lanes) }, { nanos })
        test.run(TrackAudio.Local("a"), threads.toList(), into::add)
        return into
    }

    /** 解码一秒的歌用一秒 */
    private inner class Listener : SongListener {
        override fun <R : Any> listen(audio: TrackAudio, consumer: (Int) -> PcmConsumer<R?>, mayContinue: () -> Boolean): R? {
            if (!available) return null
            nanos += SECOND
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

    private inner class Builder(private val lanes: Int) : SpatialMapBuilder {
        override fun push(left: FloatArray, right: FloatArray, frames: Int) {
            if (broken == lanes) throw IOException("busy")
        }

        override fun finish(mayContinue: () -> Boolean): ByteArray? {
            assertTrue(mayContinue())
            nanos += 4 * SECOND / lanes
            return null
        }

        override fun close() {
            closes++
        }
    }

    private companion object {
        const val SECOND = 1_000_000_000L
    }
}
