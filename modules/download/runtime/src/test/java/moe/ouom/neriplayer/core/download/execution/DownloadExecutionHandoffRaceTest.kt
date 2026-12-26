package moe.ouom.neriplayer.core.download.execution

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.execution.host.DefaultDownloadExecutionHost
import moe.ouom.neriplayer.core.download.execution.host.DownloadOperationEntryPoint
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionOperationStore
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadExecutionResult
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 批次准备和共享下载队列会同时接手一批里的第一首歌：
 * 队列已经开始执行时，批次才把新的尝试编号写进来。这首歌必须照常下载，不能被当成已清空而取消
 */
class DownloadExecutionHandoffRaceTest : DownloadExecutionHostTestSupport() {
    private val started = mutableListOf<Long?>()
    private val entryPoint = DownloadOperationEntryPoint { _, request ->
        started += request.attemptId
        DownloadExecutionResult.Accepted
    }

    private fun raceWithBatch(
        queuedAttempt: Long?,
        batchAttempt: Long,
        meet: (operationId: String, handOver: () -> Unit) -> Unit = ::handOverWhenRunning
    ) = runTest {
        testJournal.keepsStateOnSave = true
        val store = DownloadExecutionOperationStore { testJournal }
        val context = mockContext()
        val queued = DownloadExecutionRequest(
            operationId = "operation-first-of-batch",
            song = sampleSong(),
            attemptId = queuedAttempt
        )
        store.save(context, queued)
        val host = DefaultDownloadExecutionHost(operationStore = store, entryPoint = entryPoint, sdkInt = 28)
        meet(queued.operationId) { host.schedule(context, queued.copy(attemptId = batchAttempt)) }

        host.pump(context)

        assertEquals("COMPLETED", store.currentState(context, queued.operationId))
        assertEquals(listOf<Long?>(batchAttempt), started)
    }

    private fun handOverWhenRunning(operationId: String, handOver: () -> Unit) {
        testJournal.afterStateUpdate = { updatedId, state ->
            if (updatedId == operationId && state == "RUNNING") {
                testJournal.afterStateUpdate = null
                handOver()
            }
        }
    }

    /** 队列先为这首歌占一次名额，执行时再确认一次，批次正好插在确认和接管之间 */
    private fun handOverBeforeClaim(operationId: String, handOver: () -> Unit) {
        var admissions = 0
        testJournal.afterHostAdmission = { admittedId ->
            if (admittedId == operationId && ++admissions == 2) {
                testJournal.afterHostAdmission = null
                handOver()
            }
        }
    }

    @Test
    fun `a song handed over again right before it is claimed still starts`() =
        raceWithBatch(queuedAttempt = 7L, batchAttempt = 8L, meet = ::handOverBeforeClaim)

    @Test
    fun `a song without attempt survives the batch handing it over again`() = raceWithBatch(queuedAttempt = null, batchAttempt = 8L)

    @Test
    fun `a song with an older attempt survives the batch handing it over again`() = raceWithBatch(queuedAttempt = 7L, batchAttempt = 8L)
}
