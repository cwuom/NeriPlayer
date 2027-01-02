package moe.ouom.neriplayer.core.player.spatial.calibration

import java.io.IOException
import kotlin.coroutines.ContinuationInterceptor
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_BANDS
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_PARTS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadphoneCalibratorTest {
    /** 每次开始放的时候是第几遍 */
    private val rounds = mutableListOf<CalibrationRound>()

    private fun run(deck: CalibrationDeck, tone: CalibrationTone = AsItIs): Pair<CalibrationOutcome, HeadphoneCalibrator> = runBlocking {
        lateinit var calibrator: HeadphoneCalibrator
        val noting = object : CalibrationDeck by deck {
            override suspend fun play(sound: LiveSound, volume: Float, into: LiveRecording) {
                if (sound is CalibrationScore) rounds += calibrator.progress.value.round
                deck.play(sound, volume, into)
            }
        }
        calibrator = HeadphoneCalibrator(noting, here(), tone)
        calibrator.run() to calibrator
    }

    /** 听的和放的在同一个线程里轮流来，每次跑的结果都一样 */
    private fun CoroutineScope.here() = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher

    /** 放过的每一段都数到了 */
    private fun assertAllPlayed(calibrator: HeadphoneCalibrator, count: Int) {
        assertEquals(CalibrationStep.entries.size, calibrator.progress.value.curves.size)
        assertEquals(count, calibrator.progress.value.all)
        assertEquals(count.toFloat(), calibrator.position.value)
    }

    private fun problemOf(deck: CalibrationDeck): CalibrationProblem = (run(deck).first as CalibrationOutcome.Failed).problem

    private fun near(what: String, want: Double, got: Float) =
        assertTrue("$what should be $want but was $got", abs(10 * log10(got / want)) < 0.4)

    @Test
    fun `levels survive bluetooth that drifts`() {
        for (slow in listOf(0.0, 0.002, -0.002, 0.003)) {
            val (outcome, calibrator) = run(CalibrationRoom(slow = slow))
            val ears = (outcome as CalibrationOutcome.Measured).ears
            assertEquals(HEADPHONE_BANDS * HEADPHONE_PARTS, ears.size)
            // 声音全都同时到，一起放就是直接相加；都除以普通立体声的 0.5
            val near = 1.0
            val far = 0.3
            val centre = 0.8
            val nearSide = 0.5
            val farSide = 0.2
            for (band in listOf(45, 60, 75, 90)) {
                val row = ears.subList(band * HEADPHONE_PARTS, (band + 1) * HEADPHONE_PARTS)
                near("centre", centre * centre, row[0])
                near("front", (near * near + far * far) / 2, row[1])
                near("side", (nearSide * nearSide + farSide * farSide) / 2, row[2])
                near("front pair", near * far, row[3])
                near("side pair", nearSide * farSide, row[4])
                near("centre and front", centre * (near + far) / 2, row[5])
                near("same side", (near * nearSide + far * farSide) / 2, row[6])
                near("other side", (near * farSide + far * nearSide) / 2, row[7])
            }
            assertAllPlayed(calibrator, EVERYTHING)
        }
    }

    private fun centreOf(outcome: CalibrationOutcome, band: Int): Float = (outcome as CalibrationOutcome.Measured).ears[band * HEADPHONE_PARTS]

    /** 有的耳机离开耳朵以后小得多，音量要自己调上去 */
    @Test
    fun `quiet headphones are turned up`() {
        val room = CalibrationRoom(gain = { volume -> 10.0.pow(-(1 - volume) * 5.0) }, noise = 1.2e-3)
        val (outcome, calibrator) = run(room)
        for (band in listOf(45, 60, 75, 90)) near("centre", 0.64, centreOf(outcome, band))
        assertEquals(listOf(0.4f, 0.6f, 0.8f, 1f), (room.tried + room.asked.map { it.first }).distinct())
        assertEquals("the loudest is kept", 1f, room.asked.last().first)
        assertAllPlayed(calibrator, EVERYTHING)
    }

    /** 有的耳机刚开始放的三四秒不出声，以前会少掉开头几段，还以为是声音太小 */
    @Test
    fun `headphones that wake up late are waited for`() {
        val room = CalibrationRoom(wakesAfter = CalibrationSweep.RATE * 7 / 2)
        val (outcome, calibrator) = run(room)
        for (band in listOf(45, 60, 75, 90)) near("centre", 0.64, centreOf(outcome, band))
        assertEquals("it is not turned up for that", listOf(0.4f), (room.tried + room.asked.map { it.first }).distinct())
        assertAllPlayed(calibrator, EVERYTHING)
    }

    /** 声音已经很响时，再调大麦克风就录破了 */
    @Test
    fun `loud headphones are left at the lowest volume`() {
        val room = CalibrationRoom(plain = listOf(2.0, 0.04), spread = listOf(2.0, 0.6, 1.6, 0.0, 1.0, 0.4))
        val (outcome, _) = run(room)
        near("centre", 0.64, centreOf(outcome, 60))
        assertEquals(listOf(0.4f), (room.tried + room.asked.map { it.first }).distinct())
    }

    /** 同一副耳机每次晚多少都不同，从零点三秒到两秒多；以前超过零点七五秒就把每一段认成下一段 */
    @Test
    fun `it does not matter how late the headphones are`() {
        val seconds = listOf(0.36, 0.65, 0.78, 1.42, 1.25, 2.3)
        for (turn in seconds.indices) {
            val (outcome, calibrator) = run(CalibrationRoom(late = { (seconds[(it + turn) % seconds.size] * CalibrationSweep.RATE).toInt() }))
            for (band in listOf(45, 60, 75, 90)) {
                near("centre from $turn", 0.64, centreOf(outcome, band))
                near("side from $turn", 0.145, (outcome as CalibrationOutcome.Measured).ears[band * HEADPHONE_PARTS + 2])
            }
            assertAllPlayed(calibrator, EVERYTHING)
        }
    }

    /** 有的耳机每次重新开始放，都要过好几秒才出声 */
    @Test
    fun `headphones that fall asleep between the rounds are waited for`() {
        val (outcome, calibrator) = run(CalibrationRoom(sleeps = CalibrationSweep.RATE * 8))
        near("centre", 0.64, centreOf(outcome, 60))
        assertAllPlayed(calibrator, EVERYTHING)
    }

    @Test
    fun `steps that were not played are played again`() {
        for (missing in listOf(CalibrationStep.PLAIN_LEFT, CalibrationStep.PLAIN_LEFT_AGAIN, CalibrationStep.CENTRE, CalibrationStep.NEAR_SIDE, CalibrationStep.CENTRE_AGAIN)) {
            val room = CalibrationRoom(swallows = setOf(missing.ordinal))
            val (outcome, calibrator) = run(room)
            for (band in listOf(45, 60, 75, 90)) {
                near("centre without $missing", 0.64, centreOf(outcome, band))
                near("side without $missing", 0.145, (outcome as CalibrationOutcome.Measured).ears[band * HEADPHONE_PARTS + 2])
            }
            assertTrue("$missing is repeated", room.asked.count { missing in it.second } > 1)
            val curves = calibrator.progress.value.curves
            for ((step, level) in mapOf(CalibrationStep.PLAIN_LEFT_AGAIN to 0f, CalibrationStep.CENTRE to -1.94f, CalibrationStep.CENTRE_AGAIN to -1.94f)) {
                assertTrue("$step without $missing is drawn again", curves[step.ordinal].all { abs(it - level) < 0.4f })
            }
        }
    }

    /** 只戴一只时有的耳机把左右合成一路，量出来是错的；照着提示改好以后自动往下走 */
    @Test
    fun `channels that are merged are noticed before measuring`() {
        val room = CalibrationRoom(oneChannel = 2)
        val (outcome, _) = run(room)
        near("centre", 0.64, centreOf(outcome, 60))
        assertEquals(3, room.tried.size)
        assertEquals("never louder once an earbud is worn", listOf(0.4f), (room.tried + room.asked.map { it.first }).distinct())
        val never = CalibrationRoom(oneChannel = Int.MAX_VALUE)
        assertEquals(CalibrationProblem.ONE_CHANNEL, problemOf(never))
        assertTrue("nothing is measured", never.asked.isEmpty())
    }

    @Test
    fun `hints say what to do`() = runBlocking {
        val hints = mutableListOf<CalibrationHint>()
        suspend fun hintsIn(room: CalibrationRoom): List<CalibrationHint> {
            hints.clear()
            CalibrationTryOut(room, here()) { hints += it }.run()
            return hints.distinct()
        }
        assertEquals(listOf(CalibrationHint.TRYING), hintsIn(CalibrationRoom()))
        assertEquals(listOf(CalibrationHint.TRYING, CalibrationHint.NOT_HEARD), hintsIn(CalibrationRoom(stopsAfter = 0)))
        assertEquals(listOf(CalibrationHint.TRYING, CalibrationHint.WRONG_SIDE), hintsIn(CalibrationRoom(plain = listOf(0.01, 0.5))))
        assertEquals(listOf(CalibrationHint.TRYING, CalibrationHint.ONE_CHANNEL), hintsIn(CalibrationRoom(oneChannel = 1)))
    }

    @Test
    fun `headphones that stay quiet are given up early`() {
        val room = CalibrationRoom(gain = { 1e-4 })
        assertEquals(CalibrationProblem.TOO_QUIET, problemOf(room))
        assertTrue("nothing is measured", room.asked.isEmpty())
        assertEquals(listOf(0.6f, 0.8f, 1f), room.searched)
    }

    @Test
    fun `only the disturbed steps are repeated`() {
        val room = CalibrationRoom(knocks = setOf(CalibrationStep.PLAIN_RIGHT.ordinal, CalibrationStep.entries.size))
        val (outcome, calibrator) = run(room)
        for (band in 45..95 step 5) near("centre at $band", 0.64, centreOf(outcome, band))
        val repeated = room.asked.map { it.second }
        assertEquals(listOf(CalibrationStep.plain, CalibrationStep.plain, CalibrationStep.spread), repeated.take(3))
        assertEquals(CalibrationStep.CENTRE, repeated[3].first())
        assertEquals(CalibrationStep.CENTRE_AGAIN, repeated[3].last())
        assertEquals(3, repeated[3].size)
        assertTrue(CalibrationRound.AGAIN in rounds)
        assertAllPlayed(calibrator, EVERYTHING + 6)
    }

    @Test
    fun `moving the earbud before the repeat is noticed`() {
        val room = CalibrationRoom(knocks = setOf(CalibrationStep.FAR_SIDE.ordinal), movesAfter = CalibrationStep.entries.size)
        assertEquals(CalibrationProblem.MOVED, problemOf(room))
    }

    /** 降噪一直开着会有点底噪，通透会有啸叫，都不该挡住校准 */
    @Test
    fun `steady sounds from the headphones do not matter`() {
        for (room in listOf(CalibrationRoom(noise = 1.5e-3), CalibrationRoom(whine = 0.02))) {
            val (outcome, _) = run(room)
            for (band in listOf(45, 60, 66, 75, 90)) near("centre at $band", 0.64, centreOf(outcome, band))
        }
    }

    @Test
    fun `people talking is not blamed on the volume`() = assertEquals(CalibrationProblem.TOO_NOISY, problemOf(CalibrationRoom(talking = 0.02)))

    @Test
    fun `curves show how much louder each step is`() {
        val (_, calibrator) = run(CalibrationRoom())
        val curves = calibrator.progress.value.curves
        assertTrue(curves.all { it.size == CalibrationCurve.POINTS })
        assertTrue(curves[CalibrationStep.PLAIN_LEFT.ordinal].all { abs(it) < 0.01f })
        assertTrue(curves[CalibrationStep.CENTRE.ordinal].all { abs(it + 1.94f) < 0.4f })
    }

    @Test
    fun `peaks are flattened and dips are only eased`() {
        val ears = MutableList(HEADPHONE_BANDS * HEADPHONE_PARTS) { 1f }
        for (band in 0 until HEADPHONE_BANDS) {
            val hz = CalibrationBands.middle(band)
            val level = if (hz in 3_000.0..5_000.0) 2f else if (hz in 8_000.0..11_000.0) 0.1f else 1f
            for (part in listOf(1, 3)) ears[band * HEADPHONE_PARTS + part] = level
        }
        val effect = CalibrationEffect(ears)
        assertEquals(0f, effect.before.average().toFloat(), 0.01f)
        assertTrue(effect.before.max() > 3f && effect.after.max() < 0.01f)
        assertEquals(effect.before.min() + 2f, effect.after.min(), 0.01f)
        assertNull("nothing was measured again", effect.apart)
    }

    /** 校正好以后再放一遍，量到的才算数 */
    @Test
    fun `the corrected sound is played and measured again`() {
        val room = CalibrationRoom(echo = ECHO)
        val (outcome, calibrator) = run(room, CalibrationRoom.without(ECHO))
        val measured = outcome as CalibrationOutcome.Measured
        val (before, after) = requireNotNull(CalibrationEffect(measured.ears, measured.checked).apart)
        assertTrue("the echo moves the tone by $before dB", before > 2f)
        assertTrue("but only $after dB are left", after < 0.5f)
        assertEquals(CalibrationStep.check, room.asked.last().second)
        assertEquals(CalibrationRound.CHECK, rounds.last())
        assertAllPlayed(calibrator, EVERYTHING)
        assertTrue(calibrator.describe().contains("apart ($before, $after)"))
    }

    /** 没变好可能是刚好有杂音，所以多核对一次才下结论 */
    @Test
    fun `a correction that does not help is refused`() {
        val room = CalibrationRoom()
        val (outcome, calibrator) = run(room, CalibrationRoom.without(ECHO))
        assertEquals(CalibrationProblem.NO_BETTER, (outcome as CalibrationOutcome.Failed).problem)
        assertEquals(List(2) { CalibrationStep.check }, room.asked.map { it.second }.takeLast(2))
        assertAllPlayed(calibrator, EVERYTHING + CalibrationStep.check.size)
    }

    @Test
    fun `it still works when the sound cannot be corrected`() {
        val (outcome, _) = run(CalibrationRoom()) { _, _ -> null }
        assertEquals(emptyList<Float>(), (outcome as CalibrationOutcome.Measured).checked)
    }

    @Test
    fun `problems are told apart`() {
        assertEquals(CalibrationProblem.TOO_QUIET, problemOf(CalibrationRoom(stopsAfter = 0)))
        assertEquals(CalibrationProblem.STOPPED, problemOf(CalibrationRoom(stopsAfter = 9)))
        assertEquals(CalibrationProblem.WRONG_SIDE, problemOf(CalibrationRoom(plain = listOf(0.05, 0.5))))
        assertEquals(CalibrationProblem.MOVED, problemOf(CalibrationRoom(shiftsAt = 10, shift = 0.6)))
        assertEquals(CalibrationProblem.MOVED, problemOf(CalibrationRoom(shiftsAt = 2, shift = 0.6)))
        // 没有经过空间音频：右边的音箱左耳一点都听不见
        assertEquals(CalibrationProblem.NOT_SPATIAL, problemOf(CalibrationRoom(spread = listOf(0.5, 0.002, 0.35, 0.0, 0.35, 0.002))))
        assertEquals(CalibrationProblem.INTERRUPTED, problemOf(failing(IOException("gone"))))
        assertEquals(CalibrationProblem.NO_MICROPHONE, problemOf(failing(NoMicrophoneException("none"))))
    }

    @Test
    fun `what goes wrong after the try-out is noticed too`() {
        assertEquals("the earbuds were swapped", CalibrationProblem.WRONG_SIDE, problemOf(CalibrationRoom(plainLater = listOf(0.01, 0.5))))
        assertEquals("the other earbud was put away", CalibrationProblem.ONE_CHANNEL, problemOf(CalibrationRoom(plainLater = listOf(0.5, 0.5))))
        assertEquals("the earbud fell down", CalibrationProblem.STOPPED, problemOf(CalibrationRoom(plainLater = listOf(0.0, 0.0))))
    }

    @Test
    fun `noise that starts after the try-out is answered with more volume`() {
        val room = CalibrationRoom(gain = { volume -> 10.0.pow(volume - 1.0) }, noiseLater = 2.4e-3)
        val (outcome, _) = run(room)
        near("centre", 0.64, centreOf(outcome, 60))
        assertEquals("it was quiet enough while trying", listOf(0.4f), room.tried)
        assertEquals(0.4f, room.asked.first().first)
        assertTrue("it is turned up", room.asked.last().first > 0.4f && CalibrationRound.LOUDER in rounds)
    }

    @Test
    fun `a second run starts over`() = runBlocking {
        val calibrator = HeadphoneCalibrator(CalibrationRoom(), here(), AsItIs)
        repeat(2) { assertTrue(calibrator.run() is CalibrationOutcome.Measured) }
        assertEquals(CalibrationStep.entries.size, calibrator.progress.value.curves.size)
    }

    private fun failing(error: IOException) = object : CalibrationDeck {
        override fun turnUp(volume: Float) = Unit
        override suspend fun hold(block: suspend () -> Unit) = block()
        override suspend fun play(sound: LiveSound, volume: Float, into: LiveRecording) = throw error
    }

    private companion object {
        const val ECHO = 0.5f
        val AsItIs = CalibrationTone { sweep, _ -> sweep }

        /** 一段都不用补录时放多少段 */
        val EVERYTHING = CalibrationStep.entries.size + CalibrationStep.check.size
    }
}
