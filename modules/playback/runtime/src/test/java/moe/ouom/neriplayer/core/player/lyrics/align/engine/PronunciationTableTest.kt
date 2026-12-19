package moe.ouom.neriplayer.core.player.lyrics.align.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PronunciationTableTest {
    @Test
    fun `each unit gets its own symbols and an unreadable one stays empty`() {
        val split = splitPronunciations(intArrayOf(2, 7, 8, 0, 1, 9), units = 3)

        assertEquals(listOf(listOf(7, 8), emptyList(), listOf(9)), split.map { it.toList() })
    }

    @Test
    fun `nothing readable gives no units`() {
        assertTrue(splitPronunciations(IntArray(0), units = 0).isEmpty())
    }
}
