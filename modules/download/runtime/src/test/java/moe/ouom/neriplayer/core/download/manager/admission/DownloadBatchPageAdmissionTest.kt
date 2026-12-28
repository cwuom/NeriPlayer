package moe.ouom.neriplayer.core.download.manager.admission

import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearTestHarness
import moe.ouom.neriplayer.core.download.storage.queue.DownloadRecoveryRoomStore
import moe.ouom.neriplayer.data.identity.stableKey
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DownloadBatchPageAdmissionTest {
    @get:Rule
    val directory = TemporaryFolder()

    @Test
    fun `a directory change defers existing retries and returns both operation identities`() = runBlocking {
        val harness = DownloadClearTestHarness(directory)
        harness.setUp()
        try {
            val retry = request(testSong(73L))
            val waiting = request(testSong(74L))
            DownloadExecutionRoomStore.upsert(harness.context, retry, "RETRYABLE")
            DownloadExecutionRoomStore.upsert(harness.context, waiting, WAITING_STORAGE_MUTATION_OPERATION_STATE)
            val batch = DownloadRecoveryRoomStore.WaitingStorageMutationBatchResult(
                listOf(waiting.operationId), mapOf(waiting.operationId to waiting)
            )
            val page = ManagedDownloadDirectoryMutationFence.closeAndDrain().use {
                harness.manager.admission.stageAndPromotePendingDownloadQueuePage(
                    harness.context, listOf(retry.song, waiting.song), userInitiated = false,
                    waitingBatch = batch, requiresWifiNetwork = true
                )
            }

            val expected = listOf(retry, waiting).associate { it.song.stableKey() to it.operationId }
            assertEquals(expected, page.operationIdsBySongKey)
            assertEquals(expected.values.toSet(), page.operationIds.toSet())
            for (id in expected.values) {
                assertEquals(WAITING_STORAGE_MUTATION_OPERATION_STATE, harness.fixture.state(id))
            }
        } finally {
            harness.tearDown()
        }
    }
}
