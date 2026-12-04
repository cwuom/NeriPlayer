package moe.ouom.neriplayer.core.download.manager.state

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.GlobalDownloadManager.FinalizationRecoverySnapshotCache
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadStartupRecoveryStateTest {
    private val state = DownloadStartupRecoveryState()

    @Test
    fun `initialization starts only once`() {
        assertTrue(state.tryStartInitialization())
        assertFalse(state.tryStartInitialization())
    }

    @Test
    fun `progress restore readiness completes once and releases waiters`() = runTest(UnconfinedTestDispatcher()) {
        assertFalse(state.isStartupProgressRestoreReady)
        val waiter = async { state.awaitStartupProgressRestore() }
        assertFalse(waiter.isCompleted)

        state.markStartupProgressRestoreReady()
        state.markStartupProgressRestoreReady()

        assertTrue(state.isStartupProgressRestoreReady)
        assertTrue(waiter.isCompleted)
    }

    @Test
    fun `replacing the startup watchdog cancels the previous one`() {
        val first = Job()
        val second = Job()
        state.replaceStartupWatchdog { first }
        assertTrue(first.isActive)

        state.replaceStartupWatchdog { second }

        assertTrue(first.isCancelled)
        assertTrue(second.isActive)
        second.cancel()
    }

    @Test
    fun `finalization recovery snapshot cache is stored`() {
        assertNull(state.finalizationRecoverySnapshotCache)
        val cache = FinalizationRecoverySnapshotCache(
            cacheKey = "root",
            snapshot = null,
            loadedAtElapsedMs = 1L,
            forceRefreshed = false
        )
        state.storeFinalizationRecoverySnapshot(cache)
        assertSame(cache, state.finalizationRecoverySnapshotCache)
    }

    @Test
    fun `single flight guards are independent`() {
        assertTrue(state.startupArtifactRecovery.tryBegin())
        assertTrue(state.finalizedCoverRepair.tryBegin())
        assertTrue(state.legacyPreviewClipCheck.tryBegin())
        assertTrue(state.storageExhaustionCancellation.tryBegin())
        assertTrue(state.immediatePump.tryBegin())
        assertFalse(state.immediatePump.tryBegin())
        assertFalse(state.pendingDownloadRecoverySlot.isLocked)
        assertFalse(state.startupRecoveryMutex.isLocked)
        assertFalse(state.pendingDownloadRecoveryMutex.isLocked)
        assertFalse(state.finalizationRecoverySnapshotMutex.isLocked)
    }
}
