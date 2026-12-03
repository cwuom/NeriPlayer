package moe.ouom.neriplayer.core.player.playback.attempt

import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.testing.FakeExoPlayer
import moe.ouom.neriplayer.core.player.watchdog.FakePlaybackWatchdogPort
import moe.ouom.neriplayer.core.player.watchdog.PlaybackRuntimeWatchdog
import moe.ouom.neriplayer.core.player.watchdog.PlaybackStartupWatchdog
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PlaybackUrlCandidate
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackCandidateFailoverTest {

    private class FakeCandidatePort(private val scope: CoroutineScope) : PlaybackCandidateFailoverPort {
        val fake = FakeExoPlayer()
        var displayedPositionMs = 0L
        var resumeRequested = true
        var listenTogetherActive = false
        var refreshInFlight = false
        var pendingSeekPositionMs: Long? = null
        var cacheKey: String? = "stale-key"
        val calls = mutableListOf<String>()

        override fun mainScope(): CoroutineScope = scope
        override fun player(): Player = fake.player
        override fun displayedPositionMs(): Long = displayedPositionMs
        override fun resumePlaybackRequested(): Boolean = resumeRequested
        override fun isListenTogetherActive(): Boolean = listenTogetherActive
        override fun isUrlRefreshInFlight(): Boolean = refreshInFlight
        override fun pendingSeekPositionOrNull(): Long? = pendingSeekPositionMs
        override fun currentPlaybackCacheKeyForRecovery(): String? = cacheKey

        override fun refreshForDeferredBiliAlternates(
            resumePositionMs: Long,
            reason: String,
            commandSource: PlaybackCommandSource,
            cacheKeyToInvalidateBeforeResolve: String?,
            failedNeteaseAutoBiliCandidateId: String
        ) {
            calls += "refresh($reason,position=$resumePositionMs,source=$commandSource," +
                "cache=$cacheKeyToInvalidateBeforeResolve,failed=$failedNeteaseAutoBiliCandidateId)"
        }

        override suspend fun applyCandidate(
            candidate: PlaybackUrlCandidate,
            resumePositionMs: Long,
            requestToken: Long,
            staleCacheKey: String?,
            invalidateCurrentCache: Boolean,
            recoveryReason: String
        ) {
            calls += "apply(${candidate.url},position=$resumePositionMs,token=$requestToken," +
                "stale=$staleCacheKey,invalidate=$invalidateCurrentCache,reason=$recoveryReason)"
        }
    }

    private class Harness(scope: TestScope) {
        private val clock = { scope.testScheduler.currentTime }
        val watchdogPort = FakePlaybackWatchdogPort(scope.backgroundScope)
        val port = FakeCandidatePort(scope.backgroundScope)
        val attempt = PlaybackAttemptOwner(Any(), clock)
        val runtime = PlaybackRuntimeWatchdog(watchdogPort, attempt, clock)
        val startup = PlaybackStartupWatchdog(watchdogPort, attempt, runtime, clock)
        val failover = PlaybackCandidateFailover(attempt, startup, runtime, port)
        val requestToken = attempt.advanceRequestToken()
    }

    private fun TestScope.harness() = Harness(this)

    private val resolved = SongUrlResult.Success(
        url = "https://audio.example/primary",
        candidateUrls = listOf("https://audio.example/backup")
    )

    @Test
    fun `configuring candidates resets stall tracking and moves the progress baseline`() = runTest {
        val h = harness()
        h.startup.overrideForTest { copy(recoveryAttempts = 2) }
        h.attempt.markProgressAdvanceReported()
        val runtimeToken = h.runtime.snapshotForTest().token

        h.failover.configure(resolved, resumePositionMs = 4_000L, commandSource = PlaybackCommandSource.REMOTE_SYNC)

        assertEquals(resolved.playbackCandidates(), h.attempt.candidates)
        assertEquals("https://audio.example/primary", h.attempt.currentCandidate()?.url)
        assertEquals(4_000L, h.attempt.resumePositionMs)
        assertEquals(PlaybackCommandSource.REMOTE_SYNC, h.attempt.commandSource)
        assertEquals(0, h.startup.recoveryAttempts)
        assertEquals(runtimeToken + 1L, h.runtime.snapshotForTest().token)
        assertEquals(4_000L, h.attempt.progressBaselinePositionMs)
        assertFalse(h.attempt.progressAdvanceReported)
    }

    @Test
    fun `stall refreshes keep their recovery counters when candidates are reconfigured`() = runTest {
        val h = harness()
        h.startup.overrideForTest { copy(recoveryAttempts = 2) }
        val runtimeToken = h.runtime.snapshotForTest().token

        h.failover.configure(resolved, resumePositionMs = -1L, PlaybackCommandSource.LOCAL, resetRecoveryAttempts = false)

        assertEquals(2, h.startup.recoveryAttempts)
        assertEquals(runtimeToken, h.runtime.snapshotForTest().token)
        assertEquals(0L, h.attempt.resumePositionMs)
        assertEquals(0L, h.attempt.progressBaselinePositionMs)
    }

    @Test
    fun `clearing candidates resets the attempt and both watchdog counters`() = runTest {
        val h = harness()
        h.failover.configure(resolved, resumePositionMs = 4_000L, commandSource = PlaybackCommandSource.REMOTE_SYNC)
        h.startup.overrideForTest { copy(recoveryAttempts = 3) }
        val runtimeToken = h.runtime.snapshotForTest().token

        h.failover.clear()

        assertTrue(h.attempt.candidates.isEmpty())
        assertEquals(PlaybackCommandSource.LOCAL, h.attempt.commandSource)
        assertEquals(0, h.startup.recoveryAttempts)
        assertEquals(runtimeToken + 1L, h.runtime.snapshotForTest().token)
        assertEquals(0L, h.attempt.progressBaselinePositionMs)
    }

    @Test
    fun `switching selects the next candidate and applies it on the main scope`() = runTest {
        val h = harness()
        h.failover.configure(resolved, resumePositionMs = 0L, commandSource = PlaybackCommandSource.LOCAL)
        h.port.fake.positionMs = 7_000L

        assertTrue(h.failover.trySwitchToNext("player_error", invalidateCurrentCache = true))
        assertEquals(1, h.attempt.activeUrlIndex)
        assertEquals(7_000L, h.attempt.resumePositionMs)
        assertTrue("apply waits for the main scope", h.port.calls.isEmpty())

        testScheduler.runCurrent()

        assertEquals(
            listOf(
                "apply(https://audio.example/backup,position=7000,token=${h.requestToken}," +
                    "stale=stale-key,invalidate=true,reason=player_error)"
            ),
            h.port.calls
        )
        assertFalse("no candidate is left", h.failover.trySwitchToNext("player_error", invalidateCurrentCache = false))
    }

    @Test
    fun `a stale request token cannot switch candidates`() = runTest {
        val h = harness()
        h.failover.configure(resolved, resumePositionMs = 0L, commandSource = PlaybackCommandSource.LOCAL)

        assertFalse(h.failover.trySwitchToNext("runtime_stall", false, expectedRequestToken = h.requestToken - 1L))

        testScheduler.runCurrent()
        assertEquals(0, h.attempt.activeUrlIndex)
        assertTrue(h.port.calls.isEmpty())
    }

    @Test
    fun `exhausted auto source candidates search other bilibili videos once`() = runTest {
        val h = harness()
        h.attempt.installCandidates(
            listOf(PlaybackUrlCandidate("https://audio.example/bili", deferredNeteaseAutoBiliCandidateId = "main-video")),
            resumePositionMs = 0L,
            commandSource = PlaybackCommandSource.LOCAL
        )
        h.port.fake.positionMs = 2_000L
        h.port.displayedPositionMs = 5_000L

        h.port.resumeRequested = false
        assertFalse(h.failover.trySwitchToNext("player_error", invalidateCurrentCache = true))
        h.port.resumeRequested = true
        h.port.listenTogetherActive = true
        assertFalse(h.failover.trySwitchToNext("player_error", invalidateCurrentCache = true))
        h.port.listenTogetherActive = false
        h.port.refreshInFlight = true
        assertTrue(h.failover.trySwitchToNext("player_error", invalidateCurrentCache = true))
        assertTrue(h.port.calls.isEmpty())

        h.port.refreshInFlight = false
        assertTrue(h.failover.trySwitchToNext("player_error", invalidateCurrentCache = true))
        h.port.pendingSeekPositionMs = 9_000L
        assertTrue(h.failover.trySwitchToNext("startup_stall", invalidateCurrentCache = false))

        assertEquals(
            listOf(
                "refresh(player_error_bili_alternates,position=5000,source=LOCAL,cache=stale-key,failed=main-video)",
                "refresh(startup_stall_bili_alternates,position=9000,source=LOCAL,cache=null,failed=main-video)"
            ),
            h.port.calls
        )
    }
}
