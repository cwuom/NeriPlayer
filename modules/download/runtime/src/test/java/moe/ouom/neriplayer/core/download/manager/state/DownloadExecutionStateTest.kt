package moe.ouom.neriplayer.core.download.manager.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadExecutionStateTest {
    private var nowNs = 1_000L
    private val state = DownloadExecutionState(
        songExecutionLockStripes = 4,
        metadataPostProcessingParallelism = 2,
        manualRetryBoostTtlNs = 100L,
        nanoTime = { nowNs }
    )

    @Test
    fun `song execution mutex is stable per song and striped`() {
        assertSame(state.songExecutionMutex("song-a"), state.songExecutionMutex("song-a"))
        val distinct = (0 until 64).map { state.songExecutionMutex("song-$it") }.toSet()
        assertEquals("all four stripes are used", 4, distinct.size)
    }

    @Test
    fun `metadata post processing semaphore uses the configured parallelism`() {
        assertEquals(2, state.metadataPostProcessingSemaphore.availablePermits)
    }

    @Test
    fun `artifact lease is released only by its owner`() {
        state.bindArtifactLease("song", "lease-1")
        assertFalse(state.releaseArtifactLease("song", "lease-0"))
        assertTrue(state.releaseArtifactLease("song", "lease-1"))
        assertFalse("already released", state.releaseArtifactLease("song", "lease-1"))

        state.bindArtifactLease("song", "lease-2")
        state.dropArtifactLeaseForTest("song")
        assertFalse(state.releaseArtifactLease("song", "lease-2"))
    }

    @Test
    fun `manual retry boost is consumed once within the ttl`() {
        val promoted = mutableListOf<String>()
        state.requestManualRetryTransferBoost(" op-1 ") { promoted += it; false }
        assertEquals(listOf("op-1"), promoted)

        nowNs += 100L
        assertTrue(state.consumeManualRetryTransferBoost("op-1"))
        assertFalse("a boost is consumed only once", state.consumeManualRetryTransferBoost("op-1"))
    }

    @Test
    fun `manual retry boost expires after the ttl`() {
        state.requestManualRetryTransferBoost("op-1") { false }
        nowNs += 101L
        assertFalse(state.consumeManualRetryTransferBoost("op-1"))
    }

    @Test
    fun `immediately promoted boost is withdrawn`() {
        state.requestManualRetryTransferBoost("op-1") { true }
        assertFalse(state.consumeManualRetryTransferBoost("op-1"))
    }

    @Test
    fun `blank operation ids are ignored`() {
        var promoteCalled = false
        state.requestManualRetryTransferBoost("  ") { promoteCalled = true; true }
        assertFalse(promoteCalled)
        assertFalse(state.consumeManualRetryTransferBoost(" "))
        assertFalse(state.consumeManualRetryTransferBoost("missing"))
    }
}
