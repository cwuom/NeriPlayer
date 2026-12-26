package moe.ouom.neriplayer.core.player.watchdog

import androidx.media3.common.Player
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.policy.progress.PLAYBACK_RUNTIME_READY_NOT_PLAYING_TIMEOUT_MS
import moe.ouom.neriplayer.core.player.policy.progress.PLAYBACK_RUNTIME_STALL_TIMEOUT_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.`when`

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackRuntimeWatchdogTest {
    @Test
    fun `watchdog adapters read initialization position and route mute from the player`() {
        assertEquals(PlayerManager.initialized, PlayerManagerStartupWatchdogPort.isInitialized())
        assertEquals(PlayerManager.playbackPositionFlow.value, PlayerManagerStartupWatchdogPort.displayedPositionMs())
        assertEquals(
            PlayerManager.audioRouteMuteSuppressedFlow.value,
            PlayerManagerRuntimeWatchdogPort.isAudioRouteMuteSuppressed()
        )
    }

    private class Harness(scope: TestScope) {
        // 真实时钟从不为 0，0 在看门狗里表示“还没记录过进度”
        private val clock = { scope.testScheduler.currentTime + CLOCK_OFFSET_MS }
        val port = FakePlaybackWatchdogPort(scope.backgroundScope)
        val attempt = PlaybackAttemptOwner(Any(), clock)
        val watchdog = PlaybackRuntimeWatchdog(port, attempt, clock)
        val requestToken = attempt.advanceRequestToken()

        init {
            attempt.markProgressAdvanceReported()
            port.fake.playbackState = Player.STATE_READY
            port.fake.playWhenReady = true
            port.fake.isPlaying = true
            port.fake.positionMs = 30_000L
            port.fake.bufferedDurationMs = 5_000L
        }
    }

    private fun TestScope.harness() = Harness(this)

    @Test
    fun `a stalled position escalates from soft restart to refresh and then gives up safely`() = runTest {
        val h = harness()

        h.watchdog.schedule("position_advanced")
        testScheduler.advanceTimeBy(PLAYBACK_RUNTIME_STALL_TIMEOUT_MS + 1L)
        assertEquals(listOf("focus"), h.port.calls)
        assertEquals(listOf("playWhenReady=true", "play"), h.port.fake.commands)

        testScheduler.advanceTimeBy(PLAYBACK_RUNTIME_STALL_TIMEOUT_MS)
        assertEquals(
            listOf(
                "focus",
                "switch(runtime_stall,invalidate=false,token=${h.requestToken})",
                "refresh(runtime_stall_READY,position=30000,source=LOCAL,stableQuality=null,cache=null)"
            ),
            h.port.calls
        )

        testScheduler.advanceTimeBy(PLAYBACK_RUNTIME_STALL_TIMEOUT_MS)
        assertEquals(
            listOf(
                "wakeLock(${h.requestToken},runtime_stall_exhausted)",
                "hold(runtime_stall_exhausted)",
                "error(RUNTIME_STALL)",
                "pause(runtime_stall_exhausted)"
            ),
            h.port.calls.drop(3)
        )
        assertFalse(h.watchdog.isRunning())
        assertEquals(0, h.watchdog.snapshotForTest().recoveryAttempts)
    }

    @Test
    fun `exhausted recovery while offline waits for the network instead of pausing`() = runTest {
        val h = harness()
        h.port.holdForLostSource = true
        h.watchdog.overrideForTest {
            copy(recoveryAttempts = 2, lastProgressPositionMs = 30_000L, lastProgressAtElapsedRealtimeMs = CLOCK_OFFSET_MS)
        }

        h.watchdog.schedule("position_advanced")
        testScheduler.advanceTimeBy(PLAYBACK_RUNTIME_STALL_TIMEOUT_MS + 1L)

        assertEquals(
            listOf("wakeLock(${h.requestToken},runtime_stall_exhausted)", "hold(runtime_stall_exhausted)"),
            h.port.calls
        )
    }

    @Test
    fun `moving position records progress and clears recovery attempts`() = runTest {
        val h = harness()

        h.watchdog.schedule("position_advanced")
        testScheduler.advanceTimeBy(PLAYBACK_RUNTIME_STALL_TIMEOUT_MS + 1L)
        assertEquals(1, h.watchdog.snapshotForTest().recoveryAttempts)

        h.port.fake.positionMs = 31_000L
        testScheduler.advanceTimeBy(1_500L)

        val state = h.watchdog.snapshotForTest()
        assertEquals(0, state.recoveryAttempts)
        assertEquals(31_000L, state.lastProgressPositionMs)
        assertEquals(listOf("focus"), h.port.calls)
    }

    @Test
    fun `ready without playing uses the short timeout`() = runTest {
        val h = harness()
        h.port.fake.isPlaying = false

        h.watchdog.schedule("is_playing_false")
        testScheduler.advanceTimeBy(PLAYBACK_RUNTIME_READY_NOT_PLAYING_TIMEOUT_MS)
        assertTrue(h.port.calls.isEmpty())
        testScheduler.advanceTimeBy(PLAYBACK_RUNTIME_STALL_POLL_PERIOD_MS)

        assertEquals(listOf("focus"), h.port.calls)
    }

    @Test
    fun `local songs without an alternate keep the queue after the soft restart`() = runTest {
        val h = harness()
        h.port.localSong = true

        h.watchdog.schedule("position_advanced")
        testScheduler.advanceTimeBy(PLAYBACK_RUNTIME_STALL_TIMEOUT_MS * 2 + 1L)

        assertEquals(
            listOf("focus", "switch(runtime_stall,invalidate=false,token=${h.requestToken})"),
            h.port.calls
        )
    }

    @Test
    fun `suppressed output is never treated as a stall`() = runTest {
        val h = harness()
        h.port.audioRouteMuted = true

        h.watchdog.schedule("position_advanced")
        testScheduler.advanceTimeBy(PLAYBACK_RUNTIME_STALL_TIMEOUT_MS * 5)

        assertTrue(h.port.calls.isEmpty())
        assertTrue(h.watchdog.isRunning())
    }

    @Test
    fun `watchdog arms only after progress and outside refresh or casting`() = runTest {
        val h = harness()
        h.attempt.resetProgressBaseline(0L)
        h.watchdog.schedule("state_ready")
        assertFalse(h.watchdog.isRunning())

        h.attempt.markProgressAdvanceReported()
        h.port.urlRefreshInFlight = true
        h.watchdog.schedule("state_ready")
        assertFalse(h.watchdog.isRunning())

        h.port.urlRefreshInFlight = false
        h.port.castingActive = true
        h.watchdog.schedule("state_ready")
        assertFalse(h.watchdog.isRunning())

        h.port.castingActive = false
        h.watchdog.schedule("state_ready")
        val job = h.watchdog.snapshotForTest().job
        assertTrue(h.watchdog.isRunning())
        assertEquals(30_000L, h.watchdog.snapshotForTest().lastProgressPositionMs)

        h.watchdog.schedule("progress_tick")
        assertSame("a running watchdog is kept", job, h.watchdog.snapshotForTest().job)
    }

    @Test
    fun `a newer request token or a reset ends the polling`() = runTest {
        val h = harness()

        h.watchdog.schedule("position_advanced")
        h.attempt.advanceRequestToken()
        testScheduler.advanceTimeBy(PLAYBACK_RUNTIME_STALL_POLL_PERIOD_MS + 1L)
        assertFalse(h.watchdog.isRunning())

        h.watchdog.schedule("position_advanced")
        assertTrue(h.watchdog.isRunning())
        h.watchdog.reset("pause")
        testScheduler.advanceTimeBy(PLAYBACK_RUNTIME_STALL_TIMEOUT_MS * 3)

        assertFalse(h.watchdog.isRunning())
        assertTrue(h.port.calls.isEmpty())
    }

    @Test
    fun `runtime watch needs a playing session that already made progress`() = runTest {
        listOf(
            case("manager not initialized") { port.initialized = false },
            case("player not initialized") { port.playerInitialized = false },
            case("media still loading") { attempt.beginMediaLoad(0L) },
            case("no current song") { port.song = null },
            case("no media item") { port.fake.mediaItem = null },
            case("playback not requested") { port.resumeRequested = false },
            case("not asked to play") { port.fake.playWhenReady = false },
            case("playback ended") { port.fake.playbackState = Player.STATE_ENDED }
        ).forEach { (name, setup) ->
            val h = harness().apply(setup)
            h.watchdog.schedule("state_ready")
            assertFalse(name, h.watchdog.isRunning())
        }

        val rebuffering = harness()
        rebuffering.port.fake.playbackState = Player.STATE_BUFFERING
        rebuffering.watchdog.schedule("state_buffering")
        assertTrue("a mid-track rebuffer is watched", rebuffering.watchdog.isRunning())
    }

    @Test
    fun `polling stops once a url refresh takes over`() = runTest {
        val h = harness()

        h.watchdog.schedule("position_advanced")
        testScheduler.advanceTimeBy(PLAYBACK_RUNTIME_STALL_POLL_PERIOD_MS + 1L)
        assertTrue(h.watchdog.isRunning())
        h.port.urlRefreshInFlight = true
        testScheduler.advanceTimeBy(PLAYBACK_RUNTIME_STALL_POLL_PERIOD_MS)

        assertFalse(h.watchdog.isRunning())
        assertNull(h.watchdog.snapshotForTest().job)
        assertTrue(h.port.calls.isEmpty())
    }

    @Test
    fun `a replaced polling loop exits on its next wake and keeps the newer job`() = runTest {
        val h = harness()
        h.watchdog.schedule("position_advanced")
        val stale = h.watchdog.snapshotForTest().job!!
        val newer = Job()
        h.watchdog.overrideForTest { copy(job = newer, token = token + 1L) }

        testScheduler.advanceTimeBy(PLAYBACK_RUNTIME_STALL_POLL_PERIOD_MS + 1L)

        assertTrue(stale.isCompleted)
        assertSame(newer, h.watchdog.snapshotForTest().job)
        assertTrue(h.port.calls.isEmpty())
        newer.cancel()
    }

    @Test
    fun `a failing soft restart with an unreadable buffer still escalates on the next stall`() = runTest {
        val h = harness()
        val player = h.port.fake.player
        doThrow(IllegalStateException("player released")).`when`(player).play()
        `when`(player.totalBufferedDuration).thenThrow(IllegalStateException("player released"))

        h.watchdog.schedule("position_advanced")
        testScheduler.advanceTimeBy(PLAYBACK_RUNTIME_STALL_TIMEOUT_MS + 1L)
        assertEquals(listOf("focus"), h.port.calls)
        assertEquals(1, h.watchdog.snapshotForTest().recoveryAttempts)

        testScheduler.advanceTimeBy(PLAYBACK_RUNTIME_STALL_TIMEOUT_MS)
        assertEquals(
            listOf(
                "focus",
                "switch(runtime_stall,invalidate=false,token=${h.requestToken})",
                "refresh(runtime_stall_READY,position=30000,source=LOCAL,stableQuality=null,cache=null)"
            ),
            h.port.calls
        )
    }

    @Test
    fun `the second stall stops at a successful candidate switch`() = runTest {
        val h = harness()
        h.port.switchCandidateResult = true

        h.watchdog.schedule("position_advanced")
        testScheduler.advanceTimeBy(PLAYBACK_RUNTIME_STALL_TIMEOUT_MS * 2 + 1L)

        assertEquals(
            listOf("focus", "switch(runtime_stall,invalidate=false,token=${h.requestToken})"),
            h.port.calls
        )
    }

    private fun case(name: String, setup: Harness.() -> Unit) = name to setup

    private companion object {
        const val CLOCK_OFFSET_MS = 10_000L
        const val PLAYBACK_RUNTIME_STALL_POLL_PERIOD_MS = 1_500L
    }
}
