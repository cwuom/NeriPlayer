package moe.ouom.neriplayer.core.player.spatial.probe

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

    private suspend fun TestScope.measure(vararg ways: VocalWay): List<SpatialSpeed> {
        val speeds = mutableListOf<SpatialSpeed>()
        SpatialSpeedTest(Listener(), StandardTestDispatcher(testScheduler), { Builder() }, { nanos }).run(TrackAudio.Local("a"), ways.toList(), speeds::add)
        return speeds
    }

    private fun way(step: SpatialStep, threads: Int, perWindow: Long) = VocalWay(step, threads, "m") {
        OpenVocals(object : VocalWindows {
            override val layout = KaraokeStftLayout()
            override fun separate(layout: KaraokeStftLayout, input: FloatArray, validFrames: Int, output: FloatArray) {
                nanos += perWindow
            }
        }) { closes++ }
    }

    /** 解码一秒的歌用一秒 */
    private inner class Listener : SongListener {
        override fun <R : Any> listen(audio: TrackAudio, consumer: (Int) -> PcmConsumer<R?>, mayContinue: () -> Boolean): R? {
            if (!available) return null
            nanos += 1_000_000_000L
            return consumer(44_100).apply { repeat(100) { push(FloatArray(441), FloatArray(441), 441) } }.finish()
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
