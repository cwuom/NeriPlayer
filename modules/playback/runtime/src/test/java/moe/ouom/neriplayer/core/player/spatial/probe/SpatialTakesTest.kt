package moe.ouom.neriplayer.core.player.spatial.probe

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.insight.PcmConsumer
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.spatial.SongListener
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialTakesTest {
    /** 每一帧左边是它的序号，右边是负的，截到了哪里一看就知道 */
    private fun hear(consumer: ExcerptConsumer, seconds: Double, block: Int = 7): Excerpt? {
        var at = 0
        val frames = (seconds * RATE).toInt()
        while (at < frames) {
            val count = minOf(block, frames - at)
            consumer.push(FloatArray(block), FloatArray(block) { (at + it).toFloat() }, count)
            at += count
        }
        return consumer.finish()
    }

    private fun Excerpt.lefts() = FloatArray(frames) { stereo[it * 2] }

    @Test
    fun `a passage starts where it was asked to`() {
        val cut = hear(ExcerptConsumer(RATE, from = 2.5, length = 1.0), seconds = 9.0)!!
        assertEquals(2.5, cut.seconds, 1e-9)
        assertArrayEquals(FloatArray(RATE) { 250f + it }, cut.lefts(), 0f)
        assertEquals("the right side", -250f, cut.stereo[1], 0f)
    }

    @Test
    fun `near the end it starts earlier and keeps its length`() {
        val cut = hear(ExcerptConsumer(RATE, from = 8.5, length = 1.0), seconds = 9.0)!!
        assertEquals(8.0, cut.seconds, 1e-9)
        assertArrayEquals(FloatArray(RATE) { 800f + it }, cut.lefts(), 0f)
    }

    @Test
    fun `short songs are kept whole and silence gives nothing`() {
        val cut = hear(ExcerptConsumer(RATE, from = -1.0, length = 2.0), seconds = 0.5)!!
        assertEquals(0.0, cut.seconds, 1e-9)
        assertArrayEquals(FloatArray(RATE / 2) { it.toFloat() }, cut.lefts(), 0f)
        assertNull(ExcerptConsumer(RATE, 0.0, 1.0).finish())
    }

    /** 截够就停，不用等整首解码完 */
    @Test
    fun `decoding stops once the passage is there`() = runTest {
        var pushed = 0
        var given: Excerpt? = null
        val listener = listening(seconds = 200.0) { pushed = it }
        val takes = SpatialTakes(listener, StandardTestDispatcher(testScheduler)) { map, excerpt, lead ->
            given = excerpt
            assertArrayEquals(byteArrayOf(5), map)
            assertEquals(1.0, lead, 0.0)
            List(3) { byteArrayOf(it.toByte()) }
        }
        val files = takes.make(TrackAudio.Local("song"), byteArrayOf(5), from = 40.0)!!

        assertEquals(SpatialTake.entries, files.map { it.take })
        assertEquals(listOf(0, 1, 2), files.map { it.wav.single().toInt() })
        assertEquals("one second to warm up", 39.0, given!!.seconds, 1e-9)
        assertEquals(31 * RATE, given!!.frames)
        assertTrue("$pushed", pushed <= 71 * RATE)
    }

    @Test
    fun `nothing comes out when the core or the decoder has nothing`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        assertNull(SpatialTakes(listening(5.0) {}, dispatcher) { _, _, _ -> null }.make(TrackAudio.Local("song"), byteArrayOf(5), 0.0))
        val away = object : SongListener {
            override fun <R : Any> listen(audio: TrackAudio, consumer: (Int) -> PcmConsumer<R?>, mayContinue: () -> Boolean): R? = null
        }
        assertNull(SpatialTakes(away, dispatcher) { _, _, _ -> error("nothing was heard") }.make(TrackAudio.Local("song"), byteArrayOf(5), 0.0))
    }

    private fun listening(seconds: Double, pushed: (Int) -> Unit) = object : SongListener {
        override fun <R : Any> listen(audio: TrackAudio, consumer: (Int) -> PcmConsumer<R?>, mayContinue: () -> Boolean): R? {
            val to = consumer(RATE)
            for (block in 0 until (seconds * 10).toInt()) {
                if (!mayContinue()) return null
                to.push(FloatArray(RATE / 10) { 0.1f }, FloatArray(RATE / 10), RATE / 10)
                pushed((block + 1) * RATE / 10)
            }
            return to.finish()
        }
    }

    private companion object {
        const val RATE = 100
    }
}
