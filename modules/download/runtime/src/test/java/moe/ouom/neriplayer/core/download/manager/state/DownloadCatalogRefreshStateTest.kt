package moe.ouom.neriplayer.core.download.manager.state

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadCatalogRefreshStateTest {
    @Test
    fun `refresh job and active force flag are attached and cleared`() {
        val state = DownloadCatalogRefreshState()
        val job = Job()

        state.attachRefreshJob(job)
        state.updateActiveForceRefresh(true)
        assertSame(job, state.refreshJob)
        assertTrue(state.activeForceRefresh)

        state.clearRefreshJob()
        state.updateActiveForceRefresh(false)
        assertNull(state.refreshJob)
        assertFalse(state.activeForceRefresh)
        job.cancel()
    }

    @Test
    fun `pending force refresh is marked together and cleared together`() {
        val state = DownloadCatalogRefreshState()
        assertFalse(state.pendingRefresh)
        assertFalse(state.pendingForceRefresh)

        state.markPendingForceRefresh()
        assertTrue(state.pendingRefresh)
        assertTrue(state.pendingForceRefresh)

        state.clearPendingRefresh()
        assertFalse(state.pendingRefresh)
        assertFalse(state.pendingForceRefresh)
    }

    @Test
    fun `waiters are tracked until removed and snapshots are copies`() {
        val state = DownloadCatalogRefreshState()
        val waiter = CompletableDeferred<ManagedLibraryRefreshOutcome>()

        state.addWaiter(waiter)
        val snapshot = state.waitersSnapshot()
        assertTrue(state.hasWaiter(waiter))
        assertEquals(listOf(waiter), snapshot)

        state.removeWaiter(waiter)
        assertFalse(state.hasWaiter(waiter))
        assertTrue(state.waitersSnapshot().isEmpty())
        assertEquals(listOf(waiter), snapshot)
    }

    @Test
    fun `directory refresh operations are registered by id`() {
        val state = DownloadCatalogRefreshState()

        state.addDirectoryRefreshOperation("op")
        assertTrue(state.isDirectoryRefreshOperation("op"))
        assertFalse(state.isDirectoryRefreshOperation("other"))

        state.removeDirectoryRefreshOperation("op")
        assertFalse(state.isDirectoryRefreshOperation("op"))
    }

    @Test
    fun `scan ids increase and refreshing flag is published`() {
        val state = DownloadCatalogRefreshState()

        assertEquals(1L, state.nextScanId())
        assertEquals(2L, state.nextScanId())
        assertEquals(2L, state.scanSequence())

        state.updateRefreshing(true)
        assertTrue(state.isRefreshing.value)
        state.updateRefreshing(false)
        assertFalse(state.isRefreshing.value)
    }

    @Test
    fun `test hooks override refresh state and scan sequence`() {
        val state = DownloadCatalogRefreshState()
        val job = Job()

        state.overrideForTest(
            refreshJob = job,
            activeForceRefresh = true,
            pendingRefresh = true,
            pendingForceRefresh = false
        )
        state.restoreScanSequenceForTest(41L)

        assertSame(job, state.refreshJob)
        assertTrue(state.activeForceRefresh)
        assertTrue(state.pendingRefresh)
        assertFalse(state.pendingForceRefresh)
        assertEquals(42L, state.nextScanId())
        job.cancel()
    }
}
