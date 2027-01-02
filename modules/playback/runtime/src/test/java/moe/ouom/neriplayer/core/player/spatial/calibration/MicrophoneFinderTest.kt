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
    private companion object {
        /** 贴准时比底噪大二十几分贝，和真手机上量到的差不多 */
        val ordinary = { _: Float -> 0.045 }
    }

    private val told = mutableListOf<CalibrationHint>()
    private val near = mutableListOf<Float>()

    private fun search(room: CalibrationRoom): CalibrationProblem? = runBlocking {
        val here = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        MicrophoneFinder(room, here, { if (told.lastOrNull() != it) told += it }, near::add).run()
    }

    /** 已经怼着麦克风了，不用再绕一圈 */
    @Test
    fun `holding it against the microphone is enough`() {
        val room = CalibrationRoom(hand = { 0.0 })

        assertNull(search(room))

        assertEquals(listOf(CalibrationHint.LOOP, CalibrationHint.HOLD, CalibrationHint.FOUND), told)
        assertEquals(listOf(0.6f), room.searched)
        assertTrue("${room.searchedFor}", room.searchedFor < 3)
        assertTrue(near.last() > 0.9f)
    }

    @Test
    fun `a trembling hand still counts as holding it`() {
        val room = CalibrationRoom(hand = { t -> abs(0.3 * sin(t * 9)) })

        assertNull(search(room))

        assertTrue("${room.searchedFor}", room.searchedFor < 3)
    }

    @Test
    fun `once around and back finds it too`() {
        val room = CalibrationRoom(gain = ordinary)

        assertNull(search(room))

        assertEquals(listOf(CalibrationHint.LOOP, CalibrationHint.BACK, CalibrationHint.HOLD, CalibrationHint.FOUND), told.filter { it != CalibrationHint.CLOSER }.distinct())
        // 六秒半回到麦克风，停住以后很快就找到了
        assertTrue("${room.searchedFor}", room.searchedFor in 6.5..9.0)
        assertTrue(near.min() < 0.1f)
    }

    /** 听得到却不够清楚：先请用户左右挪、贴近，过了很久还不行才边放边调响 */
    @Test
    fun `quiet headphones are turned up while they play`() {
        val room = CalibrationRoom(hand = { 0.0 }, gain = { if (it < 0.7f) 0.003 else 0.03 })

        assertNull(search(room))

        assertEquals(CalibrationHint.CLOSER, told[1])
        assertEquals(CalibrationHint.FOUND, told.last())
        assertEquals(listOf(0.6f, 0.8f), room.searched)
        assertTrue("${room.searchedFor}", room.searchedFor in 10.0..15.0)
    }

    /** 还在慢慢找的时候不能越来越响 */
    @Test
    fun `taking a while to get there does not make it louder`() {
        val room = CalibrationRoom(gain = ordinary, hand = { t -> if (t < 9) 6.0 else 0.0 })

        assertNull(search(room))

        assertTrue(CalibrationHint.CLOSER in told)
        assertEquals(listOf(0.6f), room.searched)
    }

    /** 刚才有更响的地方时先请人回去，还是停在附近不走也算，离得太远的不算 */
    @Test
    fun `a louder place nearby is mentioned but not insisted on`() {
        fun passingThenStopping(away: Double) = CalibrationRoom(gain = ordinary, hand = { t -> if (t < 5) abs(3.5 - t) * 8 else away })
        val near = passingThenStopping(1.2)

        assertNull(search(near))
        assertTrue(CalibrationHint.BACK in told)
        assertTrue("${near.searchedFor}", near.searchedFor in 6.5..9.0)
        told.clear()

        assertEquals(CalibrationProblem.NOT_FOUND, search(passingThenStopping(6.0)))
        assertTrue(CalibrationHint.FOUND !in told)
        assertEquals(CalibrationHint.BACK, told.last())
    }

    @Test
    fun `sliding along without stopping finds nothing`() {
        assertEquals(CalibrationProblem.NOT_FOUND, search(CalibrationRoom(gain = ordinary, hand = { t -> abs(t * 10 % 24 - 12) })))

        assertTrue(CalibrationHint.FOUND !in told)
    }

    @Test
    fun `just clear enough does not flicker`() {
        val trail = MicrophoneTrail()
        fun listen(vararg shares: Double) = (1..30).map { trail.add(Nearness(-30.0, shares[it % shares.size], -50.0)) }.distinct()

        assertEquals(listOf(CalibrationHint.LOOP), listen(0.8, 0.84))
        trail.clear()
        assertEquals(listOf(CalibrationHint.LOOP, CalibrationHint.HOLD, CalibrationHint.FOUND), listen(0.95, 0.8))
        trail.clear()
        // 一个字、一声碰撞盖住一瞬间，不用重新来
        val knocked = (1..30).map { trail.add(Nearness(-30.0, if (it == 15) 0.2 else 0.98, -50.0)) }
        assertEquals(CalibrationHint.FOUND, knocked[23])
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
        assertTrue("${room.searchedFor} ${room.searched}", room.searchedFor in 14.0..15.5)
    }

    @Test
    fun `the right earbud alone is reported as the wrong one`() {
        assertEquals(CalibrationProblem.WRONG_SIDE, search(CalibrationRoom(plain = listOf(0.01, 0.5))))

        assertTrue(CalibrationHint.FOUND !in told)
    }

    /** 右耳机就放在手机旁边，左耳机才刚拿过来 */
    @Test
    fun `the other earbud lying near the phone is not taken for the wrong one`() {
        val room = CalibrationRoom(held = { t -> listOf(0.5 * CalibrationRoom.reachAt(CalibrationRoom.onceAround(t)), 0.03) }, reach = { 1.0 }, gain = ordinary)

        assertNull(search(room))

        assertTrue(CalibrationHint.WRONG_SIDE !in told)
    }

    @Test
    fun `headphones that are quiet are turned up and silent ones are reported`() {
        val quiet = CalibrationRoom(gain = { if (it < 0.7f) 1e-4 else 1.0 })

        assertNull(search(quiet))
        assertEquals(listOf(0.6f, 0.8f), quiet.searched)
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
        assertEquals(CalibrationProblem.TOO_NOISY, search(CalibrationRoom(noise = 0.06)))
    }

    @Test
    fun `neither noise nor a steady tone is taken for the headphones`() {
        val random = java.util.Random(1)
        val noise = FloatArray(FindingEar.NEEDED) { (0.1 * random.nextGaussian()).toFloat() }
        val hum = FloatArray(FindingEar.NEEDED) { (0.2 * sin(it * 0.3) + 0.0001 * random.nextGaussian()).toFloat() }

        for (sound in listOf(noise, hum, FloatArray(FindingEar.NEEDED))) assertTrue(!FindingEar.hear(sound, sound.size).heard)
    }
}
