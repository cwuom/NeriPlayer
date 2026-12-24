package moe.ouom.neriplayer.mod.audio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AttemptRaceTest {
    private val pace = AttemptPace(patienceMillis = 1_500, graceMillis = 700, parallel = 3)
    private val started = mutableListOf<Pair<String, Long>>()
    private val cancelled = mutableListOf<String>()

    /** 每个候选：多久以后回答，回答的是不是失败 */
    private suspend fun TestScope.race(vararg candidates: Triple<String, Long, Boolean>): String? =
        firstAnswer(candidates.toList(), pace) { (name, millis, works) ->
            started += name to currentTime
            try {
                delay(millis)
            } catch (error: CancellationException) {
                cancelled += name
                throw error
            }
            name.takeIf { works }
        }

    @Test
    fun failuresMoveOnAtOnceWithoutAskingAnyoneTwice() = runTest {
        assertEquals("c", race(Triple("a", 100, false), Triple("b", 50, false), Triple("c", 10, true), Triple("d", 0, true)))
        assertEquals(listOf("a" to 0L, "b" to 100L, "c" to 150L), started)
        assertEquals(160L, currentTime)
    }

    @Test
    fun silenceStartsTheNextOneAlongside() = runTest {
        assertEquals("b", race(Triple("a", 60_000, true), Triple("b", 200, true)))
        assertEquals("1500 of patience, 200 to answer, 700 for the better one", 2_400L, currentTime)
        assertEquals(listOf("a"), cancelled)
    }

    @Test
    fun betterAnswerWinsWhenItIsNearlyThere() = runTest {
        assertEquals("a", race(Triple("a", 2_000, true), Triple("b", 100, true)))
        assertEquals(2_000L, currentTime)
    }

    @Test
    fun onlyAFewRunAtOnceAndAllFailuresEndTheRace() = runTest {
        assertNull(race(*Array(5) { Triple("$it", 10_000L, false) }))
        assertEquals(listOf(0L, 1_500L, 3_000L, 10_000L, 11_500L), started.map { it.second })
        assertNull(firstAnswer(emptyList<String>(), pace) { it })
    }

    @Test
    fun sharedWorkRunsOnceAndSurvivesAnImpatientCaller() = runTest {
        val shared = SharedWork<String>(backgroundScope, lingerMillis = 10_000)
        var runs = 0
        val slow: suspend () -> String? = { runs++; delay(8_000); "address" }
        assertNull("gives up after its own budget", shared.await("song", 5_000, slow))
        assertEquals("the second caller joins the same work", "address", shared.await("song", 30_000, slow))
        assertEquals(1, runs)
        assertEquals(8_000L, currentTime)
        assertEquals("a finished answer is not kept", "address", shared.await("song", 30_000, slow))
        assertEquals(2, runs)
    }

    @Test
    fun sharedWorkStopsWhenNobodyIsLeft() = runTest {
        val shared = SharedWork<String>(backgroundScope, lingerMillis = 10_000)
        val stopped = CompletableDeferred<Long>()
        val endless: suspend () -> String? = {
            try {
                awaitCancellation()
            } finally {
                stopped.complete(currentTime)
            }
        }
        val listener = launch { shared.await("song", 60_000, endless) }
        runCurrent()
        val other = launch { shared.await("song", 60_000, endless) }
        runCurrent()
        listener.cancelAndJoin()
        delay(5_000)
        assertFalse("someone is still waiting", stopped.isCompleted)
        other.cancelAndJoin()
        assertEquals("a skipped song is dropped almost at once", 5_300L, stopped.await())
    }

    @Test
    fun repeatedSilenceIsRememberedForAWhile() {
        var now = 0L
        val slow = SlowAttempts { now }
        slow.gaveUp("flac")
        assertFalse(slow.isSlow("flac"))
        slow.gaveUp("flac")
        assertTrue(slow.isSlow("flac"))
        assertFalse(slow.isSlow("320k"))
        now += 10 * 60 * 1000
        assertFalse("worth another try", slow.isSlow("flac"))
        slow.gaveUp("flac")
        assertTrue(slow.isSlow("flac"))
        slow.answered("flac")
        assertFalse(slow.isSlow("flac"))
    }
}
