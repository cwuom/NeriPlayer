package moe.ouom.neriplayer.core.download.manager.state

import kotlinx.coroutines.Job
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore.DownloadBatchIdentity
import moe.ouom.neriplayer.data.model.download.BatchDownloadPresentationState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadBatchPresentationRegistryTest {
    private val registry = DownloadBatchPresentationRegistry()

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
