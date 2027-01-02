package moe.ouom.neriplayer.core.player.spatial.calibration

import moe.ouom.neriplayer.data.model.playback.spatial.EarTuning
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_BANDS
import moe.ouom.neriplayer.data.model.playback.spatial.HEADPHONE_PARTS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TuningQuestionsTest {
    private val asked = mutableListOf<TuningPair>()

    /** 一直问到完，[choose] 看到的是两种音色，不知道哪个排在前面 */
    private fun run(flip: () -> Boolean = { false }, choose: (EarTuning, EarTuning) -> EarTuning?): EarTuning {
        val questions = TuningQuestions(flip)
        asked.clear()
        while (true) {
            val pair = questions.now ?: return questions.found
            asked += pair
            questions.answer(
                when (choose(pair.first, pair.second)) {
                    null -> TuningAnswer.SAME
                    pair.first -> TuningAnswer.FIRST
                    else -> TuningAnswer.SECOND
                }
            )
        }
    }

    /** 喜欢 [liked] 的人，总是选离它近的那个；一样近就说差不多 */
    private fun liking(liked: EarTuning): (EarTuning, EarTuning) -> EarTuning? = { first, second ->
        fun far(it: EarTuning) = (it.presence - liked.presence).let { d -> d * d } + (it.treble - liked.treble).let { d -> d * d }
        listOf(first, second).minBy(::far).takeIf { far(first) != far(second) }
    }

    @Test
    fun `someone who knows what sounds right gets it within five pairs`() {
        for (liked in listOf(EarTuning(-3f, 1f), EarTuning(3f, -3f), EarTuning(-1f, -1f), EarTuning(1f, 3f))) {
            for (flip in listOf(false, true)) assertEquals(liked, run({ flip }, liking(liked)))
            assertEquals(listOf(1, 2, 3, 4, 5), asked.map { it.number })
            assertEquals(List(5) { 5 }, asked.map { it.all })
        }
    }

    @Test
    fun `hearing no difference changes nothing and ends early`() {
        assertEquals(EarTuning(), run { _, _ -> null })
        assertEquals(listOf(1 to 5, 2 to 4), asked.map { it.number to it.all })
    }

    /** 觉得现在这样正好的人，差得远的两个一样远，只好说差不多 */
    @Test
    fun `someone who likes it as it is keeps it`() = assertEquals(EarTuning(), run(choose = liking(EarTuning())))

    /** 最后和没调过的比，没选中调过的就不算数 */
    @Test
    fun `a result that is not picked again is dropped`() {
        val last = { first: EarTuning, second: EarTuning -> first == EarTuning() || second == EarTuning() }
        assertEquals(EarTuning(), run { first, second -> if (last(first, second)) EarTuning() else first })
        assertEquals(EarTuning(), run { first, second -> if (last(first, second)) null else first })
        assertEquals(5, asked.size)
    }

    @Test
    fun `which one comes first is random and answers after the end are ignored`() {
        val kept = TuningQuestions { false }.now
        val flipped = TuningQuestions { true }.now
        assertEquals(kept?.first to kept?.second, flipped?.second to flipped?.first)

        val questions = TuningQuestions()
        repeat(9) { questions.answer(TuningAnswer.SAME) }
        assertNull(questions.now)
        assertEquals(EarTuning(), questions.found)
    }

    /** 播放时按到耳边有多响来压，所以要更柔和，就得把那一段当成更响 */
    @Test
    fun `a softer choice makes playback hold that part back`() {
        val ears = List(HEADPHONE_BANDS * HEADPHONE_PARTS) { if (it / HEADPHONE_PARTS < 20) 0f else 1f }
        assertSame(ears, ears.tunedBy(EarTuning()))

        val tuned = ears.tunedBy(EarTuning(presence = -3f, treble = 2f))
        fun near(hertz: Double): Double {
            val band = (0 until HEADPHONE_BANDS).minBy { kotlin.math.abs(CalibrationBands.middle(it) - hertz) }
            return decibels(tuned[band * HEADPHONE_PARTS].toDouble())
        }
        assertEquals(0.0, near(1_300.0), 1e-3)
        assertEquals(3.0, near(3_200.0), 1e-3)
        assertEquals(-2.0, near(9_000.0), 1e-3)
        assertTrue("${near(5_600.0)}", near(5_600.0) in -2.0..3.0)
        // 没量到的还是零，核心库靠它认出从哪里开始量到了
        assertEquals(0f, tuned.first())
    }
}
