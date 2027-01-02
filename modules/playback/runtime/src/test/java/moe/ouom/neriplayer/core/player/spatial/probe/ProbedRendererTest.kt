@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.spatial.probe

import androidx.media3.common.C
import moe.ouom.neriplayer.core.player.audio.output.PcmFormat
import moe.ouom.neriplayer.core.player.spatial.sink.SpatialRoute
import moe.ouom.neriplayer.core.player.spatial.sink.SurroundRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ProbedRendererTest {
    private var now = 10_000L
    private val probe = SurroundProbe { now }

    @Test
    fun `nothing is changed while the circle is off`() {
        for (encoding in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT)) {
            val source = Blocks(encoding)
            val expected = ByteArray(source.next().remaining()).also { source.next().get(it) }
            val block = checkNotNull(renderer(source).pull())
            assertEquals(ByteBuffer.wrap(expected), block)
        }
    }

    @Test
    fun `two finished channels are left alone`() {
        probe.circling = true
        val source = Blocks(C.ENCODING_PCM_16BIT, SpatialRoute.APP.channels)
        val renderer = renderer(source)
        renderer.start(0.0)
        assertEquals(source.next(), renderer.pull())
    }

    @Test
    fun `the whole song goes round from one place to the next`() {
        for (encoding in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT)) {
            probe.circling = true
            val renderer = renderer(Blocks(encoding))
            renderer.start(0.0)
            val heard = mutableListOf<Int>()
            // 四个位置各两秒，再回到第一个
            repeat(RATE * 9 / BLOCK) {
                val block = checkNotNull(renderer.pull())
                val middle = block.position() + BLOCK / 2 * block.remaining() / BLOCK
                val loud = (0 until SpatialRoute.SYSTEM.channels).filter { channel -> sample(block, encoding, middle, channel) > 0.05f }
                assertTrue("only one channel at a time: $loud", loud.size <= 1)
                loud.singleOrNull()?.let { if (heard.lastOrNull() != it) heard += it }
            }
            assertEquals(listOf(0, 1, 5, 4, 0), heard)
        }
    }

    @Test
    fun `where the sound is depends on the position in the song`() {
        probe.circling = true
        for (start in listOf(1.0, 3.0, 5.0, 7.0, 201.0, -1.0)) {
            val renderer = renderer(Blocks(C.ENCODING_PCM_FLOAT))
            renderer.start(start)
            val block = checkNotNull(renderer.pull())
            val loud = (0 until SpatialRoute.SYSTEM.channels).filter { sample(block, C.ENCODING_PCM_FLOAT, 0, it) > 0.05f }
            assertEquals("from $start s", listOf(SurroundProbe.SEATS[SurroundProbe.seatAt(start)]), loud)
        }
        assertEquals(listOf(0, 0, 1, 2, 3, 0), listOf(0.0, 1.9, 2.0, 4.1, 7.9, 8.0).map(SurroundProbe::seatAt))
    }

    @Test
    fun `it is known whether surround is playing`() {
        val renderer = renderer(Blocks(C.ENCODING_PCM_16BIT))
        assertFalse(probe.playing)
        renderer.pull()
        assertTrue(probe.playing)
        now += 5_000
        assertFalse("paused", probe.playing)
    }

    private fun renderer(source: Blocks) = ProbedRenderer(source, source.format, probe)

    private fun sample(block: ByteBuffer, encoding: Int, start: Int, channel: Int): Float =
        if (encoding == C.ENCODING_PCM_FLOAT) block.getFloat(start + channel * 4) else block.getShort(start + channel * 2) / 32_768f

    /** 六个声道各放一个固定的值 */
    private class Blocks(private val encoding: Int, override val channels: Int = SpatialRoute.SYSTEM.channels) : SurroundRenderer {
        private val bytes = if (encoding == C.ENCODING_PCM_FLOAT) 4 else 2
        val format = PcmFormat(RATE, channelCount = 2, encoding, frameBytes = 2 * bytes)

        fun next(): ByteBuffer = ByteBuffer.allocateDirect(BLOCK * channels * bytes).order(ByteOrder.nativeOrder()).apply {
            repeat(BLOCK) {
                for (level in LEVELS.take(channels)) if (encoding == C.ENCODING_PCM_FLOAT) putFloat(level) else putShort((level * 32_768).toInt().toShort())
            }
            flip()
        }

        override fun pull(): ByteBuffer = next()
        override fun start(songSeconds: Double) = Unit
        override fun push(input: ByteBuffer) = 0
        override fun finish() = Unit
        override fun place(map: ByteArray) = Unit
        override fun release() = Unit
    }

    private companion object {
        const val RATE = 8_000
        const val BLOCK = 100
        val LEVELS = floatArrayOf(0.1f, 0.1f, 0.2f, 0.3f, 0.1f, 0.1f)
    }
}
