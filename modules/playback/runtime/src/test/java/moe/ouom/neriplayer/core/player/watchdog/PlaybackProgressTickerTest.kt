package moe.ouom.neriplayer.core.player.watchdog

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackProgressTickerTest {

    @Test
    fun `start runs the tick on the given scope until stopped`() = runTest {
        val ticker = PlaybackProgressTicker()
        var ticks = 0
        assertFalse(ticker.isRunning())

        ticker.start(backgroundScope) {
            ticks++
            awaitCancellation()
        }
        testScheduler.runCurrent()
        val job = ticker.jobForTest()

        assertTrue(ticker.isRunning())
        assertTrue("tick body must run once started, ticks=$ticks", ticks == 1)

        ticker.stop()

        assertFalse(ticker.isRunning())
        assertNull(ticker.jobForTest())
        assertTrue(job?.isCancelled == true)
    }

    @Test
    fun `burst requests coalesce and a stopped session cannot wake its replacement`() = runTest {
        val ticker = PlaybackProgressTicker()
        var count = 0
        ticker.start(backgroundScope) {
            repeat(2) {
                ticker.awaitNext(3_000L)
                count++
            }
        }
        testScheduler.runCurrent()
        repeat(5) { ticker.requestRefresh() }
        testScheduler.runCurrent()
        assertEquals(1, count)
        ticker.requestRefresh()
        ticker.stop()
        ticker.requestRefresh()
        ticker.start(backgroundScope) {
            ticker.awaitNext(3_000L)
            count++
        }
        testScheduler.runCurrent()
        assertEquals(1, count)
        testScheduler.advanceTimeBy(3_000L)
        testScheduler.runCurrent()
        assertEquals(2, count)
    }

    @Test
    fun `a finished tick no longer counts as running`() = runTest {
        val ticker = PlaybackProgressTicker()

        ticker.start(backgroundScope) {}
        testScheduler.runCurrent()

        assertFalse(ticker.isRunning())
        ticker.stop()
        assertNull(ticker.jobForTest())
    }
}
