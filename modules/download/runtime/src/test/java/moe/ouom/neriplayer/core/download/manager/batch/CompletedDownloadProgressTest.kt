package moe.ouom.neriplayer.core.download.manager.batch

import android.content.Context
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.generation.DownloadRequestGenerationTracker
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.batch.presentation.DownloadBatchMemberPersistence
import moe.ouom.neriplayer.core.download.manager.batch.request.DownloadBatchRequests
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadProgressController
import moe.ouom.neriplayer.core.download.manager.state.DownloadProgressCheckpointState
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressStore
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import moe.ouom.neriplayer.data.model.download.DownloadStage
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class CompletedDownloadProgressTest {
    private val context = mock(Context::class.java).also { `when`(it.applicationContext).thenReturn(it) }

    @Test
    fun `a long batch does not keep the progress of songs that are finished`() = runTest {
        val state = DownloadProgressCheckpointState()
        val tasks = mock(DownloadTaskStore::class.java)
        val controller = DownloadProgressController(
            this, tasks, state, mock(DownloadAdmission::class.java), mock(DownloadBatchPresentation::class.java),
            mock(DownloadBatchMemberPersistence::class.java), { context }, { AudioDownloadProgressStore(8) },
            mock(BatchMemberSettlementPort::class.java)
        )
        val requests = DownloadBatchRequests(
            this, mock(DownloadAdmission::class.java), tasks, DownloadRequestGenerationTracker(), state
        )

        val finished = (1L..3L).map { "op-$it" }
        finished.forEachIndexed { index, operation ->
            controller.updateDownloadProgress(savingCover(operation, "song-$index"))
            requests.scheduleCompletedTaskRemoval(context, "song-$index", 1L, admissionTicket = 1L, operationId = operation)
        }
        controller.updateDownloadProgress(savingCover("op-running", "song-running"))
        assertEquals("cards still on the page keep their progress", finished + "op-running", state.operations())

        testScheduler.advanceUntilIdle()

        assertEquals(listOf("op-running"), state.operations())
        assertEquals(setOf("op-running"), state.latestProgressStore.snapshot.value.keys)
    }

    private fun DownloadProgressCheckpointState.operations() =
        latestProgressStore.snapshotValues().map { it.operationId }

    private fun savingCover(operationId: String, songKey: String) = DownloadProgress(
        songKey = songKey,
        songId = 1L,
        fileName = songKey,
        bytesRead = 100L,
        totalBytes = 100L,
        speedBytesPerSec = 0L,
        stage = DownloadStage.ASSETS_ENRICHING,
        attemptId = 1L,
        operationId = operationId
    )
}
