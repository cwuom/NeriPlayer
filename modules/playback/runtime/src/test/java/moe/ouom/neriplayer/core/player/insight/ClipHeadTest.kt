package moe.ouom.neriplayer.core.player.insight

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipHeadTest {
    @Test
    fun `only the start is kept and reading can stop there`() {
        val head = ClipHead(sampleRate = 4, maxSeconds = 20)
        repeat(19) { second -> head.push(second) }
        assertFalse(head.full)
        repeat(5) { second -> head.push(19 + second) }
        assertTrue(head.full)

        val clip = head.finish()
        assertEquals(80, clip.samples.size)
        assertEquals(4, clip.sampleRate)
        assertEquals(19f, clip.samples.last())
    }

    @Test
    fun `short sounds are not padded`() {
        val head = ClipHead(sampleRate = 4, maxSeconds = 20)
        head.push(7)
        assertArrayEquals(floatArrayOf(7f, 7f, 7f, 7f), head.finish().samples, 0f)
    }

    @Test
    fun `very high sample rates are merged down across block borders`() {
        val head = ClipHead(sampleRate = 192_000, maxSeconds = 1)
        head.push(floatArrayOf(1f, 2f, 3f), FloatArray(3), 3)
        head.push(floatArrayOf(6f, 8f), FloatArray(2), 2)
        val clip = head.finish()
        assertEquals(48_000, clip.sampleRate)
        assertArrayEquals(floatArrayOf(3f), clip.samples, 0f)
        assertEquals(44_100, ClipHead(sampleRate = 88_200, maxSeconds = 1).finish().sampleRate)
    }

    private fun ClipHead.push(value: Int) = push(FloatArray(4) { value.toFloat() }, FloatArray(4), 4)
}
