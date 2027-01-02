package moe.ouom.neriplayer.core.player.spatial.calibration

import kotlin.coroutines.ContinuationInterceptor
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 耳机贴着手机边缘绕，找到麦克风才往下量 */
class MicrophoneFinderTest {
    private val told = mutableListOf<CalibrationHint>()
    private val near = mutableListOf<Float>()

    private fun search(room: CalibrationRoom): CalibrationProblem? = runBlocking {
        val here = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        MicrophoneFinder(room, here, { if (told.lastOrNull() != it) told += it }, near::add).run()
    }

    @Test
    fun `once around and back is enough`() {
        val room = CalibrationRoom()

        assertNull(search(room))

        assertEquals(listOf(CalibrationHint.LOOP, CalibrationHint.BACK, CalibrationHint.HOLD, CalibrationHint.FOUND), told)
        // 六秒半回到麦克风，停住大约半秒就找到了
        assertTrue("${room.searchedFor}", room.searchedFor in 6.5..7.8)
        assertTrue(near.min() < 0.1f)
        assertTrue(near.last() > 0.9f)
    }

    @Test
    fun `sliding past quickly needs one more touch`() {
        // 一秒滑过去四十厘米，经过时录到的比贴住时小得多
        val room = CalibrationRoom(hand = { t -> if (t < 3) abs(2 - t) * 40 else if (t < 5) 0.0 else if (t < 6) 15.0 else 0.0 })

        assertNull(search(room))

        assertTrue(told.indexOf(CalibrationHint.AGAIN) in 0 until told.lastIndexOf(CalibrationHint.BACK))
        assertTrue("${room.searchedFor}", room.searchedFor in 6.3..7.8)
    }

    @Test
    fun `stopping somewhere else is not the microphone`() {
        // 经过了麦克风，却停在两厘米外
        val room = CalibrationRoom(hand = { t -> if (t < 5) abs(3.5 - t) * 8 else 2.0 })

        assertEquals(CalibrationProblem.NOT_FOUND, search(room))

        assertEquals(CalibrationHint.BACK, told.last())
        assertTrue(CalibrationHint.FOUND !in told)
    }

    @Test
    fun `holding still without going around proves nothing`() {
        val room = CalibrationRoom(hand = { 3.0 })

        assertEquals(CalibrationProblem.NOT_FOUND, search(room))

        assertEquals(listOf(CalibrationHint.LOOP), told)
    }

    @Test
    fun `a place that sounds different is not the same place`() {
        // 响度一样，音色不一样：第二次碰到的是别的孔
        val trail = MicrophoneTrail()
        fun at(level: Double, tilt: Double) = Nearness(level, DoubleArray(6) { (it - 2.5) * tilt }, ours = 1.0)

        repeat(3) { trail.add(at(-60.0, 0.0)) }
        repeat(3) { trail.add(at(-30.0, 0.0)) }
        repeat(3) { trail.add(at(-60.0, 0.0)) }

        assertEquals(CalibrationHint.AGAIN, (1..20).map { trail.add(at(-30.0, 6.0)) }.last())
        repeat(3) { trail.add(at(-60.0, 0.0)) }
        assertEquals(CalibrationHint.FOUND, (1..20).map { trail.add(at(-30.0, 0.5)) }.last())
    }

    @Test
    fun `one touch that was louder by chance does not block the rest`() {
        val trail = MicrophoneTrail()
        fun at(level: Double) = Nearness(level, DoubleArray(6), ours = 1.0)
        fun touch(level: Double): CalibrationHint {
            val last = (1..20).map { trail.add(at(level)) }.last()
            repeat(3) { trail.add(at(-60.0)) }
            return last
        }

        // 响一点的：再贴两次都一样就行
        touch(-25.0)
        assertEquals(listOf(CalibrationHint.AGAIN, CalibrationHint.AGAIN, CalibrationHint.FOUND), listOf(-30.0, -30.5, -29.5).map(::touch))
        trail.clear()
        // 响得多的也一样
        touch(-22.0)
        assertEquals(listOf(CalibrationHint.BACK, CalibrationHint.BACK, CalibrationHint.FOUND), listOf(-30.0, -30.5, -29.5).map(::touch))
    }

    @Test
    fun `people talking do not matter`() {
        val room = CalibrationRoom(talking = 0.004)

        assertNull(search(room))

        assertTrue("${room.searchedFor}", room.searchedFor in 6.5..9.0)
    }

    @Test
    fun `the right earbud is noticed and the left one is then found`() {
        // 先拿右耳机绕回来，听说拿错了，再换成左耳机贴上去
        fun swapped(seconds: Double) = seconds > 12
        val room = CalibrationRoom(
            hand = { t -> if (t in 10.0..14.0) 15.0 else CalibrationRoom.onceAround(t) },
            held = { seconds -> if (swapped(seconds)) listOf(0.5, 0.01) else listOf(0.01, 0.5) }
        )

        assertNull(search(room))

        assertTrue(CalibrationHint.WRONG_SIDE in told)
        assertEquals(CalibrationHint.FOUND, told.last())
        assertTrue("${room.searchedFor}", room.searchedFor in 14.0..15.5)
    }

    @Test
    fun `the right earbud alone is reported as the wrong one`() {
        assertEquals(CalibrationProblem.WRONG_SIDE, search(CalibrationRoom(plain = listOf(0.01, 0.5))))

        assertTrue(CalibrationHint.FOUND !in told)
    }

    /** 右耳机就放在手机旁边，左耳机才刚拿过来 */
    @Test
    fun `the other earbud lying near the phone is not taken for the wrong one`() {
        val room = CalibrationRoom(held = { t -> listOf(0.5 * CalibrationRoom.reachAt(CalibrationRoom.onceAround(t)), 0.03) }, reach = { 1.0 })

        assertNull(search(room))

        assertTrue(CalibrationHint.WRONG_SIDE !in told)
    }

    @Test
    fun `headphones that are quiet are turned up and silent ones are reported`() {
        val quiet = CalibrationRoom(gain = { if (it < 0.6f) 1e-4 else 1.0 })

        assertNull(search(quiet))
        assertEquals(listOf(0.4f, 0.6f), quiet.searched)
        assertTrue(CalibrationHint.NOT_HEARD in told)

        assertEquals(CalibrationProblem.TOO_QUIET, search(CalibrationRoom(gain = { 0.0 })))
    }

    @Test
    fun `headphones that wake up late are waited for`() {
        val room = CalibrationRoom(wakesAfter = CalibrationSweep.RATE * 4, hand = { t -> CalibrationRoom.onceAround(t - 5) })

        assertNull(search(room))

        assertEquals(1, room.searched.size)
    }

    @Test
    fun `both earbuds make a soft sound that never clips`() {
        for (sound in listOf(FindingSound.left, FindingSound.right)) {
            assertEquals(0.3f, sound.maxOf { abs(it) }, 1e-3f)
            assertEquals(0f, sound.average().toFloat(), 1e-4f)
        }
        val score = FindingScore()
        val first = score.next(LiveSound.LEAD + 480)

        // 开头半秒是安静的，然后从零慢慢响起来
        assertEquals(0, first.take(2 * LiveSound.LEAD).count { it != 0.toShort() })
        assertTrue(first.maxOf { abs(it.toInt()) } < 0.3 * Short.MAX_VALUE * 0.06)
    }

    /** 离得远时被周围盖住不要紧，贴上去听得清就行；一直听不清才是太吵 */
    @Test
    fun `a noisy room is only blamed when the headphones cannot be made out`() {
        assertNull(search(CalibrationRoom(noise = 0.012)))
        assertNull(search(CalibrationRoom(talking = 0.02)))
        assertEquals(CalibrationProblem.TOO_NOISY, search(CalibrationRoom(noise = 0.025)))
    }

    @Test
    fun `neither noise nor a steady tone is taken for the headphones`() {
        val random = java.util.Random(1)
        val noise = FloatArray(FindingEar.NEEDED) { (0.1 * random.nextGaussian()).toFloat() }
        val hum = FloatArray(FindingEar.NEEDED) { (0.2 * sin(it * 0.3) + 0.0001 * random.nextGaussian()).toFloat() }

        for (sound in listOf(noise, hum, FloatArray(FindingEar.NEEDED))) assertTrue(!FindingEar.hear(sound, sound.size).heard)
    }
}
