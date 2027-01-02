package moe.ouom.neriplayer.core.player.spatial.calibration

import kotlin.random.Random
import moe.ouom.neriplayer.data.model.playback.spatial.EarTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TuningQuestionsTest {
    private val asked = mutableListOf<TuningPair>()

    /** 一直问到完，[choose] 看到的是两种音色，不知道哪个排在前面 */
    private fun run(seed: Int = 0, choose: (TuningPair) -> EarTuning?): TuningQuestions {
        val questions = TuningQuestions(Random(seed))
        asked.clear()
        while (true) {
            val pair = questions.now ?: return questions
            asked += pair
            questions.answer(
                when (choose(pair)) {
                    null -> TuningAnswer.SAME
                    pair.first -> TuningAnswer.FIRST
                    else -> TuningAnswer.SECOND
                }
            )
        }
    }

    /** 喜欢 [liked] 的人，总是选离它近的那个；一样近就说差不多 */
    private fun liking(liked: EarTuning): (TuningPair) -> EarTuning? = { pair ->
        fun far(it: EarTuning) = listOf(it.presence - liked.presence, it.treble - liked.treble, it.bass - liked.bass).sumOf { d -> d.toDouble() * d }
        pair.both.minBy(::far).takeIf { far(pair.first) != far(pair.second) }
    }

    private val TuningPair.both get() = listOf(first, second)

    /** 又薄又尖的那一组，答案明摆着 */
    private val TuningPair.plain get() = both.any { it.presence == 6f }

    @Test
    fun `someone who knows what sounds right gets it`() {
        for ((seed, liked) in listOf(EarTuning(-3f, 1f, 3f), EarTuning(3f, -3f, -1f), EarTuning(-1f, -1f, 1f), EarTuning(1f, 3f, -3f)).withIndex()) {
            val questions = run(seed, liking(liked))
            assertEquals(liked, questions.found)
            assertFalse(questions.unsure)
            assertEquals((1..17).toList(), asked.map { it.number })
            assertEquals(List(17) { 17 }, asked.map { it.all })
            assertEquals("one obvious pair every round", 3, asked.count { it.plain })
            assertEquals("the last round compares with the untuned sound", 2, asked.takeLast(3).count { it.focus == TuningFocus.LAST && EarTuning() in it.both })
        }
    }

    /** 每一组都问两次，中间隔着别的，不能照着刚才那次点 */
    @Test
    fun `every pair comes back later in a new order`() {
        val turned = (0 until 20).flatMap { seed ->
            run(seed, liking(EarTuning(-3f, 1f, 3f)))
            asked.zipWithNext { before, after -> assertFalse("$seed", before.both.toSet() == after.both.toSet()) }
            asked.filterNot { it.plain }.groupBy { it.both.toSet() }.values.map { same ->
                assertEquals(2, same.size)
                same[0].first != same[1].first
            }
        }
        assertEquals("the order is random", 0.5, turned.count { it } / turned.size.toDouble(), 0.15)
    }

    @Test
    fun `hearing no difference changes nothing and ends early`() {
        val questions = run { pair -> if (pair.plain) EarTuning() else null }
        assertEquals(EarTuning() to false, questions.found to questions.unsure)
        assertTrue("three ranges and one obvious pair at most", asked.size <= 4)
        assertTrue("$asked", asked.zipWithNext().all { (before, after) -> after.all <= before.all })
    }

    /** 觉得现在这样正好的人，差得远的两个一样远，只好说差不多 */
    @Test
    fun `someone who likes it as it is keeps it`() = assertEquals(EarTuning(), run(choose = liking(EarTuning())).found)

    /** 只听得出低音的人，别的都不动 */
    @Test
    fun `only what is heard twice the same way is changed`() {
        var turn = 0
        val questions = run { pair ->
            when {
                pair.plain || pair.focus == TuningFocus.BASS -> liking(EarTuning(bass = 3f))(pair)
                pair.focus == TuningFocus.LAST -> pair.both.first { it != EarTuning() }
                // 齿音两次选得相反
                pair.focus == TuningFocus.HARSH -> pair.both.sortedBy { it.presence }[turn++ % 2]
                else -> null
            }
        }
        assertEquals(2, turn)
        assertEquals(EarTuning(bass = 3f) to false, questions.found to questions.unsure)
    }

    /** 最后和没调过的比，没有两次都选中调过的就不算数 */
    @Test
    fun `a result that is not picked again is dropped`() {
        val good = liking(EarTuning(-3f, 1f, 3f))
        fun last(pair: TuningPair) = pair.focus == TuningFocus.LAST
        val plain = run { pair -> if (last(pair)) EarTuning() else good(pair) }
        assertEquals("it sounded better without", EarTuning() to false, plain.found to plain.unsure)
        var turn = 0
        val torn = run { pair -> if (last(pair) && turn++ == 1) EarTuning() else good(pair) }
        assertEquals("it could not be told apart", EarTuning() to true, torn.found to torn.unsure)
    }

    @Test
    fun `missing the obvious one ends it without a change`() {
        for (wrong in listOf<(TuningPair) -> EarTuning?>({ null }, { pair -> pair.both.first { it != EarTuning() } })) {
            val questions = run { pair -> if (pair.plain) wrong(pair) else liking(EarTuning(-3f, 1f, 3f))(pair) }
            assertEquals(EarTuning() to true, questions.found to questions.unsure)
            assertTrue(asked.last().plain)
        }
    }

    /** 乱点的人，以前有一半会得出一个结果 */
    @Test
    fun `clicking at random hardly ever changes anything`() {
        val clicks = Random(7)
        val changed = (0 until 4_000).count { seed -> run(seed) { pair -> if (clicks.nextBoolean()) pair.first else pair.second }.found != EarTuning() }
        assertTrue("$changed of 4000", changed < 4_000 * 0.04)
    }

    @Test
    fun `answers after the end are ignored`() {
        val questions = TuningQuestions()
        repeat(20) { questions.answer(TuningAnswer.SAME) }
        assertNull(questions.now)
        assertEquals(EarTuning(), questions.found)
    }

    /** 核心库按这个次序认：先是量出来的，最后三个是微调 */
    @Test
    fun `playback gets the tuning after the measured numbers`() {
        val ears = listOf(1f, 2f)
        assertSame(ears, ears.tunedBy(EarTuning()))
        assertEquals(listOf(1f, 2f, -3f, 1f, 2f), ears.tunedBy(EarTuning(presence = -3f, treble = 1f, bass = 2f)))
    }
}
