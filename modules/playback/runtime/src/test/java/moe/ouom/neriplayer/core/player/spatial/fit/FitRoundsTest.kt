package moe.ouom.neriplayer.core.player.spatial.fit

import java.io.IOException
import java.util.Random
import kotlin.math.abs
import moe.ouom.neriplayer.core.player.spatial.calibration.TuningLoop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FitRoundsTest {
    /** 拖到最像 [size] 的地方 */
    private fun FitRound.placeOf(size: Double): Float = (0..1000).map { it / 1000f }.minBy { abs(sizeAt(it) - size) }

    /** 每次都拖到差不多 [sizes] 里那么大，听着在哪边就答哪边 */
    private fun listener(seed: Long, sizes: List<Double>): FitResult {
        val rounds = FitRounds(Random(seed))
        for (size in sizes) {
            val round = checkNotNull(rounds.now)
            rounds.answer(round.placeOf(size), round.onLeft)
        }
        assertNull(rounds.now)
        return checkNotNull(rounds.result)
    }

    @Test
    fun `a steady listener gets what was heard`() {
        for (seed in 1L..20L) {
            assertEquals(FitResult.Fitted(1f), listener(seed, List(4) { 1.0 }))
            assertEquals(FitResult.Fitted(1.1f), listener(seed, List(4) { 1.1 }))
            assertEquals(FitResult.Fitted(0.92f), listener(seed, List(4) { 0.92 }))
        }
    }

    /** 几次差得越多，改得越少 */
    @Test
    fun `a wavering listener changes less`() {
        val steady = FitRounds.fitted(listOf(1.1, 1.1, 1.1, 1.1)) as FitResult.Fitted
        val wavering = FitRounds.fitted(listOf(0.9, 1.3, 0.95, 1.25)) as FitResult.Fitted
        assertTrue("${wavering.head}", wavering.head > 1f && wavering.head < steady.head)
        assertEquals(FitResult.Unsteady, FitRounds.fitted(listOf(0.4, 1.5, 0.9, 1.6)))
    }

    @Test
    fun `nobody gets further than a real head`() {
        assertEquals(FitResult.Fitted(1.15f), listener(3, List(4) { 1.45 }))
        assertEquals(FitResult.Fitted(0.85f), listener(3, List(4) { 0.4 }))
    }

    /** 记住滑块停在哪里没有用 */
    @Test
    fun `both sides come twice and the slider means something else every time`() {
        for (seed in 1L..20L) {
            val rounds = FitRounds(Random(seed))
            val heard = List(4) { checkNotNull(rounds.now).also { rounds.answer(0.5f, it.onLeft) } }
            assertEquals(2, heard.count { it.onLeft })
            assertEquals(listOf(1, 2, 3, 4), heard.map { it.number })
            assertEquals(4, heard.map { it.sizeAt(0.5f) }.toSet().size)
            for (round in heard) assertTrue(round.sizeAt(0f) < 0.3 && round.sizeAt(1f) >= 1.5)
        }
    }

    @Test
    fun `one wrong side is asked again and two mean the sides are swapped`() {
        val rounds = FitRounds(Random(5))
        val first = checkNotNull(rounds.now)
        rounds.answer(first.placeOf(1.0), !first.onLeft)
        val again = checkNotNull(rounds.now)
        assertEquals("the same round", first.number to first.onLeft, again.number to again.onLeft)
        assertNotEquals("somewhere else on the slider", first.sizeAt(0.5f), again.sizeAt(0.5f), 1e-6)
        rounds.answer(again.placeOf(1.0), again.onLeft)
        assertNotNull(rounds.now)
        rounds.now?.let { rounds.answer(0.5f, !it.onLeft) }
        assertEquals(FitResult.Reversed, rounds.result)
        rounds.answer(0.5f, left = true)
        assertEquals(FitResult.Reversed, rounds.result)
    }

    @Test
    fun `the right side is the left one mirrored and made only once`() {
        val made = mutableListOf<Double>()
        val loops = FitLoops { size -> made += size; FloatArray(BLOCK * 2) { if (it % 2 == 0) 0.5f else 0.25f } }
        fun TuningLoop.first() = FloatArray(2).also { addTo(it, 0, 1f, 1f) }.toList()
        val left = loops.of(FitSound(onLeft = true, step = 50))
        assertEquals(listOf(0.5f, 0.25f), left.first())
        assertSame(left, loops.of(FitSound(onLeft = true, step = 50)))
        assertEquals(listOf(0.25f, 0.5f), loops.of(FitSound(onLeft = false, step = 50)).first())
        assertEquals(listOf(1.0, 1.0), made)
        assertThrows(IOException::class.java) { FitLoops { null }.of(FitSound(onLeft = true, step = 50)) }
    }

    private companion object {
        const val BLOCK = 4
    }
}
