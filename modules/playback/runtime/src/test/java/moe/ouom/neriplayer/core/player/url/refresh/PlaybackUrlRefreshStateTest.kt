package moe.ouom.neriplayer.core.player.url.refresh

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshRequestHandle
import moe.ouom.neriplayer.core.player.runtime.refresh.RefreshRequestSemantics
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackUrlRefreshStateTest {

    @Test
    fun `cooldown throttles the same key only inside the window and without an in flight refresh`() = runTest {
        val state = PlaybackUrlRefreshState(COOLDOWN_MS) { this }

        assertFalse("nothing refreshed yet", state.isCoolingDown(KEY, 1_000L, bypassCooldown = false))
        state.markRefreshStarted(KEY, 1_000L)

        assertEquals(KEY, state.lastRefreshKey)
        assertEquals(1_000L, state.lastRefreshAtMs)
        assertTrue(state.isCoolingDown(KEY, 1_000L + COOLDOWN_MS - 1, bypassCooldown = false))
        assertFalse(state.isCoolingDown(KEY, 1_000L + COOLDOWN_MS, bypassCooldown = false))
        assertFalse(state.isCoolingDown("other", 1_001L, bypassCooldown = false))
        assertFalse(state.isCoolingDown(KEY, 1_001L, bypassCooldown = true))

        state.startOrJoin(semantics()) { _, _ -> awaitCancellation() }
        assertFalse("an in flight refresh owns the key", state.isCoolingDown(KEY, 1_001L, bypassCooldown = false))
        state.cancelInFlight()
        runCurrent()
    }

    @Test
    fun `restoring the cooldown replaces both fields`() = runTest {
        val state = PlaybackUrlRefreshState(COOLDOWN_MS) { this }
        state.markRefreshStarted(KEY, 5_000L)

        state.restoreCooldownForTest(null, 0L)

        assertNull(state.lastRefreshKey)
        assertEquals(0L, state.lastRefreshAtMs)
    }

    @Test
    fun `bilibili http error refresh is claimed once per request token`() = runTest {
        val state = PlaybackUrlRefreshState(COOLDOWN_MS) { this }

        assertTrue(state.tryClaimBiliHttpErrorRefresh(7L))
        assertFalse(state.tryClaimBiliHttpErrorRefresh(7L))
        assertEquals(7L, state.biliHttpErrorRefreshRequestToken)
        assertTrue(state.tryClaimBiliHttpErrorRefresh(8L))

        state.resetBiliHttpErrorRefresh()

        assertNull(state.biliHttpErrorRefreshRequestToken)
        assertTrue(state.tryClaimBiliHttpErrorRefresh(8L))
    }

    @Test
    fun `server recovery position only answers for the remembered song`() = runTest {
        val state = PlaybackUrlRefreshState(COOLDOWN_MS) { this }

        state.rememberServerRecoveryPosition("song-a", 42_000L)

        assertEquals("song-a" to 42_000L, state.serverRecoveryPosition)
        assertEquals(42_000L, state.serverRecoveryPositionFor("song-a"))
        assertNull(state.serverRecoveryPositionFor("song-b"))

        state.clearServerRecoveryPosition()

        assertNull(state.serverRecoveryPosition)
        assertNull(state.serverRecoveryPositionFor("song-a"))
    }

    @Test
    fun `a new refresh runs once and clears itself when finished`() = runTest {
        val state = PlaybackUrlRefreshState(COOLDOWN_MS) { this }
        val ran = mutableListOf<RefreshRequestHandle>()

        state.startOrJoin(semantics()) { request, deferred ->
            ran += request
            deferred.complete(SongUrlResult.Failure)
        }

        assertTrue("registered before the lazy job starts", state.hasInFlightRefresh())
        runCurrent()
        assertEquals(1, ran.size)
        assertFalse("completion clears the in flight request", state.hasInFlightRefresh())
        assertNull(state.inFlightSemantics())
    }

    @Test
    fun `identical semantics join the running refresh instead of starting another`() = runTest {
        val state = PlaybackUrlRefreshState(COOLDOWN_MS) { this }
        val release = CompletableDeferred<Unit>()
        var runs = 0

        state.startOrJoin(semantics()) { _, deferred ->
            runs++
            release.await()
            deferred.complete(SongUrlResult.Failure)
        }
        runCurrent()
        val first = state.inFlightSemantics()
        state.startOrJoin(semantics()) { _, _ -> runs++ }
        runCurrent()

        assertSame(first, state.inFlightSemantics())
        assertEquals(1, runs)
        release.complete(Unit)
        runCurrent()
        assertFalse(state.hasInFlightRefresh())
    }

    @Test
    fun `different semantics replace and cancel the running refresh`() = runTest {
        val state = PlaybackUrlRefreshState(COOLDOWN_MS) { this }
        val deferreds = mutableListOf<CompletableDeferred<SongUrlResult>>()

        state.startOrJoin(semantics(reason = "first")) { _, deferred ->
            deferreds += deferred
            awaitCancellation()
        }
        runCurrent()
        state.startOrJoin(semantics(reason = "second")) { _, deferred ->
            deferreds += deferred
            awaitCancellation()
        }
        runCurrent()

        assertEquals("second", state.inFlightSemantics()?.reason)
        assertTrue("replaced refresh result is cancelled", deferreds.first().isCancelled)
        state.cancelInFlight()
        runCurrent()
        assertTrue(deferreds.last().isCancelled)
        assertFalse(state.hasInFlightRefresh())
    }

    @Test
    fun `a refresh cancelled before it starts still settles its result`() = runTest {
        val state = PlaybackUrlRefreshState(COOLDOWN_MS) { this }
        var ran = false

        state.startOrJoin(semantics()) { _, _ -> ran = true }
        val operation = state.startOrReuse(semantics()) { error("must reuse the registered refresh") }.operation
        state.cancelInFlight()
        runCurrent()

        assertFalse("lazy body never runs after cancellation", ran)
        assertTrue(operation.job.isCancelled)
        assertTrue(operation.deferred.isCancelled)
    }

    @Test
    fun `a refresh that ends without a result cancels its waiters`() = runTest {
        val state = PlaybackUrlRefreshState(COOLDOWN_MS) { this }
        val results = mutableListOf<CompletableDeferred<SongUrlResult>>()

        state.startOrJoin(semantics()) { _, deferred -> results += deferred }
        runCurrent()

        assertTrue("results=$results", results.single().isCancelled)
        assertFalse(state.hasInFlightRefresh())
    }

    @Test
    fun `a failing refresh hands its error to the waiters`() = runTest {
        val failure = IllegalStateException("resolver failed")
        val refreshScope = CoroutineScope(
            SupervisorJob() + StandardTestDispatcher(testScheduler) + CoroutineExceptionHandler { _, _ -> }
        )
        val state = PlaybackUrlRefreshState(COOLDOWN_MS) { refreshScope }
        val results = mutableListOf<CompletableDeferred<SongUrlResult>>()

        state.startOrJoin(semantics()) { _, deferred ->
            results += deferred
            throw failure
        }
        runCurrent()

        assertSame(failure, results.single().getCompletionExceptionOrNull())
        assertFalse(state.hasInFlightRefresh())
        refreshScope.cancel()
    }

    @Test
    fun `a refresh launched on a cancelled scope never stays in flight`() = runTest {
        val refreshScope = CoroutineScope(Job().apply { cancel() })
        val state = PlaybackUrlRefreshState(COOLDOWN_MS) { refreshScope }
        var ran = false

        state.startOrJoin(semantics()) { _, _ -> ran = true }
        runCurrent()

        assertFalse("the refresh body must not run", ran)
        assertFalse(state.hasInFlightRefresh())
        assertNull(state.inFlightSemantics())
    }

    @Test
    fun `playback intent and pending load cancel only non matching refreshes`() = runTest {
        val state = PlaybackUrlRefreshState(COOLDOWN_MS) { this }
        val resume = semantics(resumePlaybackAfterRefresh = true)
        state.startOrReuse(resume) { UrlRefreshOperation(CompletableDeferred(), Job()) }

        assertFalse(state.cancelIfPlaybackIntentChanged(true))
        assertFalse(state.cancelIfNotReusable(resume))
        assertTrue(state.hasInFlightRefresh())

        assertTrue(state.cancelIfNotReusable(resume.copy(reason = "other")))
        assertFalse(state.hasInFlightRefresh())

        val operation = state.startOrReuse(resume) { UrlRefreshOperation(CompletableDeferred(), Job()) }.operation
        assertTrue(state.cancelIfPlaybackIntentChanged(false))
        assertFalse(state.hasInFlightRefresh())
        assertTrue(operation.job.isCancelled)
        assertTrue(operation.deferred.isCancelled)
    }

    private fun semantics(
        reason: String = "test",
        resumePlaybackAfterRefresh: Boolean = true
    ) = RefreshRequestSemantics(
        songKey = KEY,
        requestGeneration = 1L,
        resumePositionMs = 0L,
        fallbackSeekPositionMs = null,
        resumePlaybackAfterRefresh = resumePlaybackAfterRefresh,
        allowFallback = false,
        reason = reason,
        resumedPlaybackCommandSource = null
    )

    private companion object {
        const val COOLDOWN_MS = 10_000L
        const val KEY = "netease-1-exhigh"
    }
}
