package moe.ouom.neriplayer.core.player.spatial.calibration

import java.nio.ByteBuffer
import java.nio.ByteOrder
import moe.ouom.neriplayer.core.player.spatial.sink.SurroundRenderer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerToneTest {
    private val sweep = FloatArray(1_000) { it / 1_000f }

    /** 渲染器一次只收一点、一块一块地给，还会晚一些；扫频的每一帧都要取到，次序也不能乱 */
    @Test
    fun `the left front speaker is taken out of the blocks the player would send`() {
        val renderer = Slow(late = 300)
        val out = leftFront(renderer)
        assertArrayEquals(FloatArray(sweep.size) { if (it < 300) 0f else sweep[it - 300] * Slow.LOUDER }, out, 1e-6f)
        assertEquals("the same on both sides", 0f, renderer.apart)
    }

    /** 给得比扫频还长时，多出来的不要 */
    @Test
    fun `what comes after the sweep is dropped`() {
        val out = leftFront(Slow(late = 0, more = 500))
        assertArrayEquals(FloatArray(sweep.size) { sweep[it] * Slow.LOUDER }, out, 1e-6f)
    }

    private fun leftFront(renderer: SurroundRenderer): FloatArray {
        val out = PlayerTone.through(renderer, FloatArray(sweep.size * 2) { sweep[it / 2] })
        return FloatArray(sweep.size) { out[it * renderer.channels] }
    }

    private class Slow(late: Int, private val more: Int = 0) : SurroundRenderer {
        override val channels = 6
        private val waiting = ArrayDeque(List(late) { 0f })
        private var ended = false
        var apart = 0f

        override fun start(songSeconds: Double) = Unit

        override fun push(input: ByteBuffer): Int {
            val frames = minOf(input.remaining() / 8, 64)
            repeat(frames) {
                val (left, right) = input.getFloat() to input.getFloat()
                apart = maxOf(apart, kotlin.math.abs(left - right))
                waiting += left * LOUDER
            }
            return frames
        }

        override fun finish() {
            ended = true
            repeat(more) { waiting += 9f }
        }

        override fun pull(): ByteBuffer? {
            val frames = minOf(waiting.size, 48)
            if (frames == 0 || frames < 48 && !ended) return null
            val block = ByteBuffer.allocateDirect(frames * channels * 4).order(ByteOrder.nativeOrder())
            repeat(frames) {
                block.putFloat(waiting.removeFirst())
                repeat(channels - 1) { other -> block.putFloat(-1f - other) }
            }
            return block.flip() as ByteBuffer
        }

        override fun place(map: ByteArray) = Unit
        override fun release() = Unit

        companion object {
            const val LOUDER = 0.5f
        }
    }
}
