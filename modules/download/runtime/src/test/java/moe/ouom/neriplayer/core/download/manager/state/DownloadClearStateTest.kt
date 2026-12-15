package moe.ouom.neriplayer.core.download.manager.state

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadClearStateTest {
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)

    @Test
    fun `schedule flags admit one round until finished`() {
        val state = DownloadClearState<String>(scope)

        assertTrue(state.tryScheduleDeferredTaskClearRecovery())
        assertFalse(state.tryScheduleDeferredTaskClearRecovery())
        state.finishDeferredTaskClearRecovery()
        assertTrue(state.tryScheduleDeferredTaskClearRecovery())

        assertTrue(state.tryScheduleTaskClearHardDeadline())
        assertFalse(state.tryScheduleTaskClearHardDeadline())
        state.finishTaskClearHardDeadline()
        assertTrue(state.tryScheduleTaskClearHardDeadline())

        assertFalse(state.isDeferredFullDeleteRecoveryScheduled())
        assertTrue(state.tryScheduleDeferredFullDeleteRecovery())
        assertTrue(state.isDeferredFullDeleteRecoveryScheduled())
        assertFalse(state.tryScheduleDeferredFullDeleteRecovery())
        state.finishDeferredFullDeleteRecovery()
        assertFalse(state.isDeferredFullDeleteRecoveryScheduled())
    }

    @Test
    fun `escalated epoch swaps and rolls back only when unchanged`() {
        val state = DownloadClearState<String>(scope)
        assertEquals(-1L, state.lastEscalatedTaskClearEpoch())

        assertEquals(-1L, state.swapLastEscalatedTaskClearEpoch(5L))
        assertFalse(state.rollbackLastEscalatedTaskClearEpoch(4L, -1L))
        assertEquals(5L, state.lastEscalatedTaskClearEpoch())
        assertTrue(state.rollbackLastEscalatedTaskClearEpoch(5L, -1L))
        assertEquals(-1L, state.lastEscalatedTaskClearEpoch())

        state.restoreLastEscalatedTaskClearEpochForTest(8L)
        assertEquals(8L, state.lastEscalatedTaskClearEpoch())
    }

    @Test
    fun `provider cleanup recovery pending is consumed once`() {
        val state = DownloadClearState<String>(scope)
        assertFalse(state.consumeFullDeleteProviderCleanupRecoveryPending())

        state.markFullDeleteProviderCleanupRecoveryPending()
        assertTrue(state.consumeFullDeleteProviderCleanupRecoveryPending())
        assertFalse(state.consumeFullDeleteProviderCleanupRecoveryPending())

        state.markFullDeleteProviderCleanupRecoveryPending()
        state.clearFullDeleteProviderCleanupRecoveryPending()
        assertFalse(state.consumeFullDeleteProviderCleanupRecoveryPending())
    }

    @Test
    fun `provider cleanup is observed once and released only by the observed operation`() {
        val state = DownloadClearState<String>(scope)
        val first = CompletableDeferred<String>()
        val second = CompletableDeferred<String>()

        assertTrue(state.observeFullDeleteProviderCleanup(first))
        assertFalse(state.observeFullDeleteProviderCleanup(first))
        assertTrue(state.observeFullDeleteProviderCleanup(second))

        assertFalse(state.releaseFullDeleteProviderCleanup(first))
        assertTrue(state.releaseFullDeleteProviderCleanup(second))
        assertFalse(state.releaseFullDeleteProviderCleanup(second))
    }

    @Test
    fun `visibility and provider coordinator start idle`() {
        val state = DownloadClearState<String>(scope)

        assertNull(state.providerCleanupCoordinator.activeOrNull())
        assertFalse(state.providerCleanupCoordinator.hasUnfinishedCleanup())
        assertFalse(state.visibility.isTaskProgressClearing.value)
    }
}
