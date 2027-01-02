package moe.ouom.neriplayer.core.player.spatial.calibration

import java.util.Random
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PingFinderTest {
    private val ping = TryOutSound.left(0.2f)
    private val start = CalibrationSweep.RATE

    /** 录好的一段探路音：晚 [late] 帧，只放出 [played] 这几声，每声后面都跟着 [echoes]（隔多少帧、几成响） */
    private fun recording(late: Int, played: IntRange, echoes: Map<Int, Double> = emptyMap(), noise: Double = 2e-4): LiveRecording {
        val random = Random(3)
        val samples = FloatArray(start + PingFinder.SEARCH + CalibrationSweep.RATE) { (noise * random.nextGaussian()).toFloat() }
        for (index in played) for ((after, level) in echoes + (0 to 1.0)) {
            val from = start + late + CalibrationPings.placeOf(index) + after
            for (i in ping.indices) if (from + i < samples.size) samples[from + i] += (ping[i] * level * 0.3).toFloat()
        }
        return LiveRecording(samples).also {
            it.start = start
            it.recorded.value = samples.size
        }
    }

    private fun originOf(live: LiveRecording): Int? = runBlocking { PingFinder(ping).find(live) }

    @Test
    fun `any two pings in a row tell how late the headphones are`() {
        for (late in listOf(2_000, 17_000, 37_440, 68_000, 90_000)) for (first in listOf(0, 3, 9, 12)) {
            val origin = originOf(recording(late, first..first + 1))
            assertNotNull("late $late from $first", origin)
            assertTrue("late $late from $first is $origin", abs(requireNotNull(origin) - start - late) < 48)
        }
    }

    /** 房间的回声很长时，夹在两声中间的也听得见 */
    @Test
    fun `echoes are not taken for pings`() {
        val origin = originOf(recording(20_000, 0..5, echoes = mapOf(13_000 to 0.1, 26_000 to 0.05)))
        assertTrue("$origin", abs(requireNotNull(origin) - start - 20_000) < 48)
    }

    @Test
    fun `one ping alone is not enough`() {
        assertNull(originOf(recording(20_000, 4..4)))
        val missing = recording(20_000, 4..4)
        for (i in ping.indices) missing.samples[start + 20_000 + CalibrationPings.placeOf(6) + i] += ping[i] * 0.3f
        assertNull("one in between is missing", originOf(missing))
    }

    @Test
    fun `a noisy place is told from silent headphones`() = runBlocking {
        for ((noise, loud) in listOf(2e-4 to false, 0.05 to true)) {
            val finder = PingFinder(ping)
            assertNull(finder.find(recording(20_000, IntRange.EMPTY, noise = noise)))
            assertEquals(loud, finder.noisy)
        }
    }

    @Test
    fun `no two gaps are alike`() {
        val gaps = (0 until CalibrationPings.COUNT - 1).map { CalibrationPings.placeOf(it + 1) - CalibrationPings.placeOf(it) }
        gaps.forEachIndexed { index, gap -> for (off in listOf(-400, 0, 400)) assertEquals(index, CalibrationPings.indexOf(gap + off)) }
        assertTrue("two together are longer than any one", gaps[0] + gaps[1] > gaps.last() + 480)
        for (gap in listOf(0, gaps[0] - 600, gaps[0] + 750, gaps.last() + 600)) assertNull("$gap", CalibrationPings.indexOf(gap))
    }

    @Test
    fun `the steps follow the last ping`() {
        val sweep = FloatArray(CalibrationSweep.LENGTH) { 0.5f }
        fun played(chunk: Int): Pair<Int, List<Short>> {
            val score = CalibrationScore(CalibrationStep.plain, sweep, ping)
            val out = mutableListOf<Short>()
            // 第二声响到一半时说可以了
            while (out.size < (LiveSound.LEAD + CalibrationPings.placeOf(1) + 4_800) * score.width) out += score.next(chunk).toList()
            score.goOn()
            while (out.size < CalibrationSweep.RATE * 7 * score.width) out += score.next(chunk).toList()
            return score.first to out
        }
        val (first, sound) = played(2_400)
        assertTrue("after the second ping has died away", first > CalibrationPings.placeOf(1) + ping.size + 4_800)
        assertFalse("before the third would have ended", first > CalibrationPings.placeOf(3))
        val left = sound.filterIndexed { i, _ -> i % 2 == 0 }
        val right = sound.filterIndexed { i, _ -> i % 2 == 1 }
        val loud = (0.5f * Short.MAX_VALUE).toInt() + 1
        for ((index, channel) in listOf(left, right, left).withIndex()) {
            val from = LiveSound.LEAD + first + index * CalibrationSweep.SLOT
            assertEquals(List(CalibrationSweep.LENGTH) { loud }, channel.subList(from, from + CalibrationSweep.LENGTH).map { it.toInt() })
        }
        assertTrue("nothing between the last ping and the first step", left.subList(LiveSound.LEAD + first - 4_800, LiveSound.LEAD + first).all { it == 0.toShort() })
        assertArrayEquals("the size of the pieces does not matter", sound.take(400_000).toShortArray(), played(1_200).second.take(400_000).toShortArray())
    }
}
