package moe.ouom.neriplayer.core.player.watchdog

import kotlinx.coroutines.Job
import moe.ouom.neriplayer.core.player.PlayerManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackStartupWatchdogCancellationTest {

    private val watchdog = PlayerManager.playbackStartupWatchdog
    private val previous = watchdog.snapshotForTest()

    @After
    fun tearDown() {
        watchdog.overrideForTest { copy(job = previous.job, token = previous.token) }
    }

    @Test
    fun `cancel stops the running startup watchdog and invalidates its token`() {
        val running = Job()
        watchdog.overrideForTest { copy(job = running, token = 11L) }

        watchdog.cancel("user_pause")

        assertTrue(running.isCancelled)
        assertNull(watchdog.snapshotForTest().job)
        assertEquals(12L, watchdog.snapshotForTest().token)
    }

    @Test
    fun `cancel without a running startup watchdog still invalidates the token`() {
        watchdog.overrideForTest { copy(job = null, token = 3L) }

        watchdog.cancel("stop")

        assertNull(watchdog.snapshotForTest().job)
        assertEquals(4L, watchdog.snapshotForTest().token)

        val finished = Job().apply { complete() }
        watchdog.overrideForTest { copy(job = finished) }

        watchdog.cancel("stop")

        assertFalse(finished.isCancelled)
        assertNull(watchdog.snapshotForTest().job)
        assertEquals(5L, watchdog.snapshotForTest().token)
    }
}
