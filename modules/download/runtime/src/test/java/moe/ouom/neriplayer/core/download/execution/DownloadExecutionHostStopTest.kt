package moe.ouom.neriplayer.core.download.execution

import moe.ouom.neriplayer.core.download.execution.host.DefaultDownloadExecutionHost
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionAdmission
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHostCancellation
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHostScheduling
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionScheduleOwnership
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionOperationStore
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DownloadExecutionHostStopTest : DownloadExecutionHostTestSupport() {
    private val store = DownloadExecutionOperationStore { testJournal }
    private val host = DefaultDownloadExecutionHost(operationStore = store, sdkInt = 28)

    @Test
    fun `scheduler stops pause active transfers but preserve committed audio for enrichment`() {
        val registry = AudioDownloadManager.operationRegistry
        val admission = DownloadExecutionAdmission()
        val cancellation = DownloadExecutionHostCancellation(
            store, 28, admission, DownloadExecutionScheduleOwnership(),
            mock(DownloadExecutionHostScheduling::class.java), { registry }, { AudioDownloadManager.cancellation }
        )
        val key = sampleSong().stableKey()
        for (id in listOf("transferring", "committed")) {
            admission.claimExecution(id)
            registry.beginSongDownloadOperation(key, id, attemptId = 1L)
            try {
                if (id == "committed") {
                    registry.markCoreCommitted(id)
                    registry.markExecutionHostPaused(id)
                }
                cancellation.prepareSchedulerStop(id, preventReschedule = false)

                if (id == "committed") {
                    assertFalse(registry.isExecutionHostPaused(id))
                    assertTrue(registry.allowsReference(key, id, 1L))
                } else {
                    assertTrue(registry.isExecutionHostPaused(id))
                    assertFalse(registry.allowsReference(key, id, 1L))
                }
            } finally {
                registry.clearCoreCommitted(id)
                registry.endSongDownloadOperation(key, id)
            }
        }
    }

    @Test
    fun `a system stop cancels a download owned by an active clear`() {
        val context = mockContext(activeClearFence = true)
        val request = DownloadExecutionRequest("clear-on-stop", sampleSong())
        store.save(context, request)

        host.stopForSystemRetry(context, request.operationId)

        assertEquals("CANCEL_REQUESTED", store.currentState(context, request.operationId))
    }

    @Test
    fun `a system stop persists the retry before pausing the active transfer`() {
        val context = statefulMockContext()
        val request = DownloadExecutionRequest("retry-on-stop", sampleSong(), attemptId = 1L)
        val registry = AudioDownloadManager.operationRegistry
        val key = request.song.stableKey()
        val id = request.operationId
        store.save(context, request)
        testJournal.forceState(id, "RUNNING", 1L)
        val pausesAtWrite = mutableListOf<Boolean>()
        testJournal.afterStateUpdate = { operationId, state ->
            if (state == "RETRYABLE") pausesAtWrite += registry.isExecutionHostPaused(operationId)
        }
        registry.beginSongDownloadOperation(key, id, attemptId = 1L)
        try {
            host.stopForSystemRetry(context, id)

            assertEquals("RETRYABLE", store.currentState(context, id))
            assertEquals(listOf(false), pausesAtWrite)
            assertTrue(registry.isExecutionHostPaused(id))
        } finally {
            registry.endSongDownloadOperation(key, id)
            registry.clearExecutionHostPaused(id)
        }
    }
}
