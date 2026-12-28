package moe.ouom.neriplayer.core.download.manager.state

import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchIdentity
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchPresentation
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchPresentationPort
import moe.ouom.neriplayer.core.download.manager.batch.presentation.DownloadBatchMemberPersistence
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.BatchDownloadPresentationState
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class DownloadBatchPresentationRegistryTest {
    private val registry = DownloadBatchPresentationRegistry()

    @Test
    fun `a large batch takes all attempt ids from one task snapshot`() = runTest {
        val tasks = mock(DownloadTaskStore::class.java)
        val active = (1L..100L).map { DownloadTask(testSong(it), null, DownloadStatus.QUEUED, it) }
        `when`(tasks.currentTasks()).thenReturn(active)
        val presentation = DownloadBatchPresentation(
            scope = this,
            batchPresentations = registry,
            taskStore = tasks,
            downloadCancellation = mock(DownloadCancellationState::class.java),
            downloadedSongCatalog = mock(DownloadedSongCatalogState::class.java),
            managedDownloadArtifactCoordinator = mock(ManagedDownloadArtifactCoordinator::class.java),
            members = DownloadBatchMemberPersistence(this, registry),
            applicationContext = { error("No storage needed") },
            currentNetworkGeneration = { 0L },
            port = mock(DownloadBatchPresentationPort::class.java)
        )
        val songs = (100L..600L).map { testSong(it) }

        val id = presentation.beginBatchDownloadPresentation(songs)

        val attempts = registry.presentations.value.getValue(id).memberAttemptIds
        assertEquals(songs.associate { it.stableKey() to it.id.takeIf { value -> value == 100L } }, attempts)
        verify(tasks).currentTasks()
        verify(tasks, never()).findTask(anyString())
    }

    @Test
    fun `presentation ids increase`() {
        assertEquals(0L, registry.lastPresentationIdForTest())
        assertEquals(1L, registry.nextPresentationId())
        assertEquals(2L, registry.nextPresentationId())
        assertEquals(2L, registry.lastPresentationIdForTest())
    }

    @Test
    fun `durable identities bind keep the first and forget`() {
        val first = DownloadBatchIdentity(batchId = "batch", generation = 1L)
        val second = DownloadBatchIdentity(batchId = "batch", generation = 2L)
        assertNull(registry.bindDurableIdentityIfAbsent(1L, first))
        assertEquals(first, registry.bindDurableIdentityIfAbsent(1L, second))
        assertEquals(first, registry.durableIdentity(1L))

        registry.bindDurableIdentity(1L, second)
        assertEquals(second, registry.durableIdentity(1L))
        registry.forgetDurableIdentity(1L)
        assertNull(registry.durableIdentity(1L))

        registry.bindDurableIdentity(2L, first)
        registry.bindDurableIdentity(3L, second)
        registry.forgetAllDurableIdentities()
        assertNull(registry.durableIdentity(2L))
        assertNull(registry.durableIdentity(3L))
    }

    @Test
    fun `presentations update through the state flow`() {
        val presentation = BatchDownloadPresentationState(id = 7L, memberAttemptIds = mapOf("song" to 1L))
        registry.update { it + (7L to presentation) }
        assertEquals(mapOf(7L to presentation), registry.presentations.value)
        registry.update { it - 7L }
        assertTrue(registry.presentations.value.isEmpty())
    }

    @Test
    fun `active batch jobs are counted`() {
        assertFalse(registry.hasActiveJobs)
        val first = Job()
        val second = Job()
        assertEquals(1, registry.registerActiveJob(first))
        assertEquals(2, registry.registerActiveJob(second))
        assertTrue(registry.hasActiveJobs)
        assertEquals(2, registry.activeJobCount)
        assertEquals(setOf(first, second), registry.activeJobsSnapshot().toSet())

        assertEquals(1, registry.unregisterActiveJob(first))
        assertEquals(0, registry.unregisterActiveJob(second))
        assertFalse(registry.hasActiveJobs)
        first.cancel()
        second.cancel()
    }
}
