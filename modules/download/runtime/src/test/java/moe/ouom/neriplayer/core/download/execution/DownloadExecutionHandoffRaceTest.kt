package moe.ouom.neriplayer.core.download.execution

import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.execution.host.DefaultDownloadExecutionHost
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionOperationStore
import moe.ouom.neriplayer.data.model.download.DownloadExecutionPumpResult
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
    private val context = mockContext()
    private val journal = CapacityBoundDownloadExecutionJournal(testJournal, admissionCapacity = 1)
    private val store = DownloadExecutionOperationStore { journal }
    private val host = DefaultDownloadExecutionHost(
        operationStore = store,
        entryPoint = { _, request ->
            started += request.attemptId
            DownloadExecutionResult.Accepted
        },
        sdkInt = 28
    )

    private fun queueSong(attempt: Long?) {
        testJournal.keepsStateOnSave = true
        store.save(context, song(attempt))
    }

    private fun song(attempt: Long?) =
        DownloadExecutionRequest(operationId = OPERATION, song = sampleSong(), attemptId = attempt)

    private fun handOverAgain() {
        host.schedule(context, song(BATCH_ATTEMPT))
    }

    private fun whenRunning(action: () -> Unit) {
        testJournal.afterStateUpdate = { operationId, state ->
            if (operationId == OPERATION && state == "RUNNING") {
                testJournal.afterStateUpdate = null
                action()
            }
        }
    }

    private fun afterReads(count: Int, action: () -> Unit) {
        var reads = 0
        testJournal.afterRead = { operationId ->
            if (operationId == OPERATION && ++reads == count) {
                testJournal.afterRead = null
                action()
            }
        }
    }

    private fun assertDownloadedOnce() {
        assertEquals("COMPLETED", store.currentState(context, OPERATION))
        assertEquals(listOf<Long?>(BATCH_ATTEMPT), started)
        assertEquals(emptySet<String>(), journal.admittedOperationIds)
    }

    @Test
    fun `a song without attempt survives the batch handing it over again`() = runTest {
        queueSong(attempt = null)
        whenRunning(::handOverAgain)

        host.pump(context)

        assertDownloadedOnce()
    }

    @Test
    fun `a song with an older attempt survives the batch handing it over again`() = runTest {
        queueSong(attempt = 7L)
        whenRunning(::handOverAgain)

        host.pump(context)

        assertDownloadedOnce()
    }

    @Test
    fun `a song handed over again right before it is claimed still starts`() = runTest {
        queueSong(attempt = 7L)
        // 队列先为这首歌占一次名额，执行时再确认一次，批次正好插在确认和接管之间
        var admissions = 0
        journal.afterHostAdmission = { operationId ->
            if (operationId == OPERATION && ++admissions == 2) {
                journal.afterHostAdmission = null
                handOverAgain()
            }
        }

        host.pump(context)

        assertDownloadedOnce()
    }

    @Test
    fun `a song handed over while its request is read starts with the new attempt`() = runTest {
        queueSong(attempt = 7L)
        whenRunning { afterReads(1, ::handOverAgain) }

        host.pump(context)

        assertDownloadedOnce()
    }

    @Test
    fun `a song handed over right before it starts goes back to the queue`() = runTest {
        queueSong(attempt = 7L)
        // 读取请求、绑定票据、核对票据各读一次，第三次之后只剩启动前的最后核对
        whenRunning { afterReads(3, ::handOverAgain) }

        assertEquals(DownloadExecutionPumpResult.ContinueAfterRetry, host.pump(context))
        assertEquals("RETRYABLE", store.currentState(context, OPERATION))
        host.pump(context)

        assertDownloadedOnce()
    }

    @Test
    fun `a song handed over before it is claimed is taken up by the next run`() = runTest {
        queueSong(attempt = 7L)
        // 执行开头读取请求和绑定票据各读一次，接着就是接管前的核对
        afterReads(2, ::handOverAgain)

        assertEquals(DownloadExecutionPumpResult.ContinueAfterRetry, host.pump(context))
        host.pump(context)

        assertDownloadedOnce()
    }

    @Test
    fun `a song that only got a new attempt before it is claimed gives its place back`() = runTest {
        queueSong(attempt = 7L)
        afterReads(2) { store.save(context, song(BATCH_ATTEMPT)) }

        assertEquals(DownloadExecutionPumpResult.ContinueAfterRetry, host.pump(context))
        assertEquals(emptySet<String>(), journal.admittedOperationIds)
        host.pump(context)

        assertDownloadedOnce()
    }

    @Test
    fun `a song stopped by the user during the hand-over is not retried`() = runTest {
        queueSong(attempt = 7L)
        whenRunning {
            afterReads(3) {
                handOverAgain()
                store.markStopped(context, OPERATION)
            }
        }

        assertEquals(DownloadExecutionPumpResult.Completed, host.pump(context))

        assertEquals(emptyList<Long?>(), started)
    }

    private companion object {
        const val OPERATION = "operation-first-of-batch"
        const val BATCH_ATTEMPT = 8L
    }
}
