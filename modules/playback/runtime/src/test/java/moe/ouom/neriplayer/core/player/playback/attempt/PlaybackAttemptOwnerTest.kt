package moe.ouom.neriplayer.core.player.playback.attempt

import kotlinx.coroutines.Job
import moe.ouom.neriplayer.core.player.runtime.stats.PENDING_TRACK_END_DEDUPLICATION_KEY
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PlaybackUrlCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackAttemptOwnerTest {
    private var nowMs = 5_000L
    private val owner = PlaybackAttemptOwner(Any()) { nowMs }

    @Test
    fun `request token only moves forward and returns the new value`() {
        assertEquals(1L, owner.advanceRequestToken())
        assertEquals(2L, owner.advanceRequestToken())
        assertEquals(2L, owner.requestToken)
    }

    @Test
    fun `media load lifecycle publishes the pending flow`() {
        owner.beginMediaLoad(12_000L)
        assertTrue(owner.isPendingMediaLoadActive())
        assertTrue(owner.pendingMediaLoad.value)
        assertEquals(12_000L, owner.pendingMediaLoadPositionMs)

        owner.updatePendingMediaLoadPosition(15_000L)
        assertEquals(15_000L, owner.pendingMediaLoadPositionMs)

        owner.markMediaLoaded(7L)
        assertFalse(owner.pendingMediaLoad.value)
        assertEquals(7L, owner.loadedMediaRequestToken)
        assertEquals("loading keeps the last requested position", 15_000L, owner.pendingMediaLoadPositionMs)

        owner.beginMediaLoad(1_000L)
        owner.cancelPendingMediaLoad(retainedPositionMs = 9_000L)
        assertFalse(owner.pendingMediaLoad.value)
        assertEquals(9_000L, owner.pendingMediaLoadPositionMs)

        owner.beginMediaLoad(1_000L)
        owner.recordLoadedMediaRequest(8L)
        assertTrue("recording the loaded request leaves the load pending", owner.pendingMediaLoadActive)
        owner.finishPendingMediaLoad()
        assertFalse(owner.pendingMediaLoad.value)
        assertEquals(8L, owner.loadedMediaRequestToken)
        assertEquals(1_000L, owner.pendingMediaLoadPositionMs)
    }

    @Test
    fun `player callbacks are rejected only while a newer request is still loading`() {
        val token = owner.advanceRequestToken()
        owner.beginMediaLoad(0L)
        assertFalse(owner.acceptsPlayerCallback())
        assertFalse(owner.exposesPlayerCallbackState())

        owner.markMediaLoaded(token)
        assertTrue(owner.acceptsPlayerCallback())
        assertTrue(owner.exposesPlayerCallbackState())

        owner.advanceRequestToken()
        assertTrue("a newer token without a pending load is a pause, not a reload", owner.acceptsPlayerCallback())
    }

    @Test
    fun `candidates install from the first entry and clear back to local defaults`() {
        val first = PlaybackUrlCandidate("https://audio.example/a")
        val second = PlaybackUrlCandidate("https://audio.example/b")

        owner.installCandidates(listOf(first, second), resumePositionMs = -40L, PlaybackCommandSource.REMOTE_SYNC)
        assertSame(first, owner.currentCandidate())
        assertEquals(0L, owner.resumePositionMs)
        assertEquals(PlaybackCommandSource.REMOTE_SYNC, owner.commandSource)

        owner.selectCandidate(1, resumePositionMs = 3_000L)
        assertSame(second, owner.currentCandidate())
        assertEquals(3_000L, owner.resumePositionMs)

        owner.clearCandidates()
        assertNull(owner.currentCandidate())
        assertEquals(0, owner.activeUrlIndex)
        assertEquals(0L, owner.resumePositionMs)
        assertEquals(PlaybackCommandSource.LOCAL, owner.commandSource)
    }

    @Test
    fun `play job is cancelled with or without dropping its handle`() {
        val job = Job()
        owner.attachPlayJob(job)
        assertTrue(owner.isPlayJobActive())

        owner.cancelPlayJobKeepingHandle()
        assertTrue(job.isCancelled)
        assertSame(job, owner.playJob)
        assertFalse(owner.isPlayJobActive())

        owner.cancelPlayJob()
        assertNull(owner.playJob)
    }

    @Test
    fun `failures, position generation and progress baseline follow their intents`() {
        owner.recordPlayFailure()
        owner.recordPlayFailure()
        assertEquals(2, owner.consecutivePlayFailures)
        owner.resetPlayFailures()
        assertEquals(0, owner.consecutivePlayFailures)

        owner.advancePositionGeneration()
        assertEquals(1L, owner.positionGeneration)

        owner.markProgressAdvanceReported()
        owner.resetProgressBaseline(-5L)
        assertFalse(owner.progressAdvanceReported)
        assertEquals(0L, owner.progressBaselinePositionMs)

        owner.resetProgressBaseline(300_000L)
        owner.lowerProgressBaseline(300_200L)
        assertEquals("playing on must not move the start", 300_000L, owner.progressBaselinePositionMs)
        owner.lowerProgressBaseline(40L)
        assertEquals(40L, owner.progressBaselinePositionMs)
        owner.markProgressAdvanceReported()
        assertTrue(owner.progressAdvanceReported)
    }

    @Test
    fun `track end deduplication records, forgets and resets`() {
        owner.recordTrackEndHandled("song-a", handledAtMs = 1_200L)
        assertEquals("song-a", owner.lastHandledTrackEndKey)
        assertEquals(1_200L, owner.lastTrackEndHandledAtMs)

        owner.forgetHandledTrackEnd()
        assertNull(owner.lastHandledTrackEndKey)
        assertEquals("forgetting the key keeps the timing guard", 1_200L, owner.lastTrackEndHandledAtMs)

        owner.markTrackEndHandledForStatsFallback(mediaId = null, fallbackSongKey = null)
        assertEquals(PENDING_TRACK_END_DEDUPLICATION_KEY, owner.lastHandledTrackEndKey)
        assertEquals(nowMs, owner.lastTrackEndHandledAtMs)

        nowMs = 9_000L
        owner.markTrackEndHandledForStatsFallback(mediaId = null, fallbackSongKey = "song-b")
        assertEquals("song-b", owner.lastHandledTrackEndKey)
        assertEquals(9_000L, owner.lastTrackEndHandledAtMs)

        owner.resetTrackEndDeduplication()
        assertNull(owner.lastHandledTrackEndKey)
        assertEquals(0L, owner.lastTrackEndHandledAtMs)
    }

    @Test
    fun `test override writes only the requested fields and still publishes the pending flow`() {
        owner.advanceRequestToken()
        owner.overrideForTest { copy(pendingMediaLoadActive = true, consecutivePlayFailures = 3) }

        assertTrue(owner.pendingMediaLoad.value)
        assertEquals(3, owner.consecutivePlayFailures)
        assertEquals(1L, owner.requestToken)

        val snapshot = owner.snapshotForTest()
        owner.finishPendingMediaLoad()
        owner.restoreForTest(snapshot)
        assertTrue(owner.pendingMediaLoad.value)
    }

    @Test
    fun `restoring a snapshot rewrites every changed field and back`() {
        val initial = owner.snapshotForTest()
        val changed = PlaybackAttemptSnapshot(
            playJob = Job(),
            requestToken = 4L,
            loadedMediaRequestToken = 3L,
            pendingMediaLoadActive = true,
            pendingMediaLoadPositionMs = 2_000L,
            candidates = listOf(PlaybackUrlCandidate("https://audio.example/c")),
            activeUrlIndex = 1,
            resumePositionMs = 6_000L,
            commandSource = PlaybackCommandSource.REMOTE_SYNC,
            consecutivePlayFailures = 2,
            positionGeneration = 5L,
            progressBaselinePositionMs = 7_000L,
            progressAdvanceReported = true,
            lastHandledTrackEndKey = "song-c",
            lastTrackEndHandledAtMs = 8_000L
        )

        owner.restoreForTest(changed)
        assertEquals(changed, owner.snapshotForTest())
        assertTrue(owner.pendingMediaLoad.value)

        owner.restoreForTest(initial)
        assertEquals(initial, owner.snapshotForTest())
        assertFalse(owner.pendingMediaLoad.value)
    }
}
