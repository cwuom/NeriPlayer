package moe.ouom.neriplayer.core.download.execution

import android.content.Context
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.execution.host.DefaultDownloadExecutionHost
import moe.ouom.neriplayer.core.download.execution.host.DownloadOperationEntryPoint
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionOperationJournal
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionOperationStore
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionPumpCursor
import moe.ouom.neriplayer.core.download.execution.scheduling.deadline.DownloadRetryDeadlineWakeCoordinator
import moe.ouom.neriplayer.core.player.download.network.resolveDownloadDispatchWindow
import moe.ouom.neriplayer.data.model.download.DownloadExecutionPumpResult
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadExecutionResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 队列里还有没开始的歌时，一轮结束后必须有下一轮 */
class DownloadExecutionPumpContinuationTest : DownloadExecutionHostTestSupport() {
    private val context = mockContext()
    private val store = DownloadExecutionOperationStore { testJournal }

    private fun queue(count: Int): List<String> = (1L..count).map { index ->
        val operationId = "operation-$index"
        store.save(context, DownloadExecutionRequest(operationId = operationId, song = sampleSong().copy(id = index)))
        operationId
    }

    private fun host(entryPoint: DownloadOperationEntryPoint) = DefaultDownloadExecutionHost(
        operationStore = store,
        entryPoint = entryPoint,
        sdkInt = 28,
        downloadParallelismProvider = { PARALLELISM }
    )

    @Test
    fun `songs behind one that used up its retries still get their turn`() = runTest {
        val operations = queue(20)
        val exhausted = operations.first()
        val exhaustedReturned = CompletableDeferred<Unit>()
        testJournal.afterStateUpdate = { operationId, state ->
            if (operationId == exhausted && state == "RETRYABLE") {
                testJournal.forceState(operationId, "INVALID", System.currentTimeMillis())
                exhaustedReturned.complete(Unit)
            }
        }
        val host = host { _, request ->
            if (request.operationId == exhausted) {
                DownloadExecutionResult.Retry
            } else {
                exhaustedReturned.await()
                DownloadExecutionResult.Accepted
            }
        }

        assertEquals(DownloadExecutionPumpResult.ContinueAfterRetry, host.pump(context))
        host.pump(context)

        assertEquals(
            operations.drop(1).associateWith { "COMPLETED" },
            operations.drop(1).associateWith { store.currentState(context, it) }
        )
    }

    @Test
    fun `a known retry time survives while songs of a cached page are started`() = runTest {
        val window = resolveDownloadDispatchWindow(PARALLELISM)
        val operations = queue(window + 2)
        val started = operations.map { CompletableDeferred<Unit>() }
        val journal = object : DownloadExecutionOperationJournal by testJournal {
            override fun listSchedulableForPumpPage(
                context: Context,
                afterCursor: DownloadExecutionPumpCursor?,
                limit: Int
            ) = testJournal.listSchedulableForPumpPage(context, afterCursor, limit).copy(nextRetryAtMs = 2_000L)

            override suspend fun listSchedulableForPumpPageSuspending(
                context: Context,
                afterCursor: DownloadExecutionPumpCursor?,
                limit: Int
            ) = listSchedulableForPumpPage(context, afterCursor, limit)
        }
        val delays = mutableListOf<Long>()
        val host = DefaultDownloadExecutionHost(
            operationStore = DownloadExecutionOperationStore { journal },
            // 一次只腾出一个位置：第二页先取一首，最后一首来自缓存页
            entryPoint = { _, request ->
                val index = operations.indexOf(request.operationId)
                started[index].complete(Unit)
                when (index) {
                    0 -> Unit
                    1 -> started[window].await()
                    else -> started[window + 1].await()
                }
                DownloadExecutionResult.Accepted
            },
            sdkInt = 28,
            downloadParallelismProvider = { PARALLELISM },
            retryDeadlineWakeCoordinator = DownloadRetryDeadlineWakeCoordinator(
                nowMs = { 1_000L },
                schedulePump = { _, delayMs -> delays.add(delayMs) }
            )
        )

        assertEquals(DownloadExecutionPumpResult.Completed, host.pump(context))

        assertEquals(listOf(1_000L), delays)
    }

    @Test
    fun `a song another host already downloads does not keep the pump spinning`() = runTest {
        val (first, second) = queue(2)
        val firstMayFinish = CompletableDeferred<Unit>()
        val secondMayFinish = CompletableDeferred<Unit>()
        val secondRunning = CompletableDeferred<Unit>()
        val host = host { _, request ->
            if (request.operationId == first) {
                firstMayFinish.await()
            } else {
                secondRunning.complete(Unit)
                secondMayFinish.await()
            }
            DownloadExecutionResult.Accepted
        }
        val outside = CoroutineScope(Dispatchers.IO)
        val requests = AtomicInteger()
        testJournal.afterHostAdmission = { operationId ->
            if (operationId == second && requests.incrementAndGet() == 1) {
                outside.launch { host.execute(context, second) }
                runBlocking { secondRunning.await() }
            }
        }

        val pump = outside.async { host.pump(context) }
        secondRunning.await()
        Thread.sleep(300)
        val requestsWhileWaiting = requests.get()
        secondMayFinish.complete(Unit)
        firstMayFinish.complete(Unit)
        pump.await()

        assertTrue("占用名额的请求次数: $requestsWhileWaiting", requestsWhileWaiting < 10)
        assertEquals("COMPLETED", store.currentState(context, first))
        assertEquals("COMPLETED", store.currentState(context, second))
    }

    @Test
    fun `a pump stopped before its song starts leaves the slot to the next one`() = runTest {
        val operation = queue(1).single()
        val started = ConcurrentLinkedQueue<String>()
        val host = host { _, request ->
            started += request.operationId
            DownloadExecutionResult.Accepted
        }

        val stopped = launch {
            val self = coroutineContext[Job]!!
            testJournal.afterHostAdmission = {
                testJournal.afterHostAdmission = null
                self.cancel()
            }
            host.pump(context)
        }
        stopped.join()
        assertEquals(emptyList<String>(), started.toList())
        host.pump(context)

        assertEquals(listOf(operation), started.toList())
        assertEquals("COMPLETED", store.currentState(context, operation))
    }

    private companion object {
        const val PARALLELISM = 2
    }
}
