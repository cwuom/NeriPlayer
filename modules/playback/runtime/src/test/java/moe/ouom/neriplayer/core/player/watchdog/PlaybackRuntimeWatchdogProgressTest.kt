package moe.ouom.neriplayer.core.player.watchdog

import android.os.SystemClock
import kotlinx.coroutines.Job
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.policy.progress.PLAYBACK_RUNTIME_STALL_POSITION_TOLERANCE_MS
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.MockedStatic
import org.mockito.Mockito.mockStatic

class PlaybackRuntimeWatchdogProgressTest {

    private val watchdog = PlayerManager.playbackRuntimeWatchdog
    private val previous = watchdog.snapshotForTest()
    private lateinit var clock: MockedStatic<SystemClock>

    @Before
    fun setUp() {
        clock = mockStatic(SystemClock::class.java)
        clock.`when`<Long> { SystemClock.elapsedRealtime() }.thenReturn(NOW_MS)
    }

    @After
    fun tearDown() {
        clock.close()
        watchdog.restoreForTest(previous)
    }

    @Test
    fun `reset cancels the running watchdog and forgets recorded progress`() {
        val running = Job()
        watchdog.overrideForTest {
            copy(
                job = running,
                token = 41L,
                recoveryAttempts = 2,
                lastProgressPositionMs = 5_000L,
                lastProgressAtElapsedRealtimeMs = 9_000L
            )
        }

        watchdog.reset("seek")

        val state = watchdog.snapshotForTest()
        assertTrue(running.isCancelled)
        assertNull(state.job)
        assertEquals(42L, state.token)
        assertEquals(0, state.recoveryAttempts)
        assertEquals(0L, state.lastProgressPositionMs)
        assertEquals(0L, state.lastProgressAtElapsedRealtimeMs)
    }

    @Test
    fun `reset without a running watchdog still invalidates the previous token`() {
        watchdog.overrideForTest { copy(job = null, token = 7L) }

        watchdog.reset("stop")

        assertEquals(8L, watchdog.snapshotForTest().token)

        val finished = Job().apply { complete() }
        watchdog.overrideForTest { copy(job = finished) }

        watchdog.reset("stop")

        assertEquals(9L, watchdog.snapshotForTest().token)
        assertFalse(finished.isCancelled)
        assertNull(watchdog.snapshotForTest().job)
    }

    @Test
    fun `first progress sample is recorded even without movement`() {
        watchdog.overrideForTest {
            copy(lastProgressPositionMs = 0L, lastProgressAtElapsedRealtimeMs = 0L, recoveryAttempts = 3)
        }

        watchdog.recordProgress(-25L)

        val state = watchdog.snapshotForTest()
        assertEquals(0L, state.lastProgressPositionMs)
        assertEquals(NOW_MS, state.lastProgressAtElapsedRealtimeMs)
        assertEquals(0, state.recoveryAttempts)
    }

    @Test
    fun `later samples refresh progress only after moving beyond the tolerance`() {
        watchdog.overrideForTest {
            copy(lastProgressPositionMs = 1_000L, lastProgressAtElapsedRealtimeMs = 4_000L, recoveryAttempts = 2)
        }

        watchdog.recordProgress(1_000L + PLAYBACK_RUNTIME_STALL_POSITION_TOLERANCE_MS)

        val unchanged = watchdog.snapshotForTest()
        assertEquals(1_000L, unchanged.lastProgressPositionMs)
        assertEquals(4_000L, unchanged.lastProgressAtElapsedRealtimeMs)
        assertEquals(2, unchanged.recoveryAttempts)

        val movedPositionMs = 1_001L + PLAYBACK_RUNTIME_STALL_POSITION_TOLERANCE_MS
        watchdog.recordProgress(movedPositionMs)

        val moved = watchdog.snapshotForTest()
        assertEquals(movedPositionMs, moved.lastProgressPositionMs)
        assertEquals(NOW_MS, moved.lastProgressAtElapsedRealtimeMs)
        assertEquals(0, moved.recoveryAttempts)
    }

    private companion object {
        const val NOW_MS = 86_400_000L
    }
}
