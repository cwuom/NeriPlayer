package moe.ouom.neriplayer.core.download.execution

import android.content.Context
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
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
import org.junit.Assert.assertNull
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
    fun `workers load their first request and the pump selects pages through suspending reads`() = runTest {
        val (direct, pumped) = queue(2)
        val reads = ConcurrentLinkedQueue<String>()
        val journal = object : DownloadExecutionOperationJournal by testJournal {
            override fun read(context: Context, operationId: String): DownloadExecutionRequest? {
                // 绑定调度票据时还会同步复核已经读过的请求
                check(operationId != direct || direct in reads)
                return testJournal.read(context, operationId)
            }

            override suspend fun readSuspending(context: Context, operationId: String): DownloadExecutionRequest? {
                reads += operationId
                return testJournal.read(context, operationId)
            }

            override fun listSchedulableForPumpPage(
                context: Context,
                afterCursor: DownloadExecutionPumpCursor?,
                limit: Int
            ): Nothing = error("Blocking page read")

            override suspend fun listSchedulableForPumpPageSuspending(
                context: Context,
                afterCursor: DownloadExecutionPumpCursor?,
                limit: Int
            ) = testJournal.listSchedulableForPumpPage(context, afterCursor, limit)
        }
        val started = ConcurrentLinkedQueue<String>()
        val host = DefaultDownloadExecutionHost(
            operationStore = DownloadExecutionOperationStore { journal },
            entryPoint = { _, request ->
                started += request.operationId
                DownloadExecutionResult.Accepted
            },
            sdkInt = 28,
            downloadParallelismProvider = { PARALLELISM }
        )

        assertEquals(DownloadExecutionResult.Accepted, host.execute(context, direct))
        assertEquals(DownloadExecutionPumpResult.Completed, host.pump(context))
        assertEquals(listOf(direct, pumped), started.toList())
        assertEquals("COMPLETED", store.currentState(context, pumped))
    }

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

    /** 另一个后台宿主已经占好位置、马上要下载 [operationId]，返回值用来归还这个位置 */
    private fun DefaultDownloadExecutionHost.holdElsewhere(operationId: String): () -> Unit {
        val token = requireNotNull(reserveTransferSlot(operationId, attemptId = null, capacity = Int.MAX_VALUE))
        return { releaseTransferReservation(operationId, token) }
    }

    private fun onRequest(operationId: String, count: Int): CompletableDeferred<Unit> {
        val reached = CompletableDeferred<Unit>()
        val requests = AtomicInteger()
        testJournal.afterHostAdmission = { requested ->
            if (requested == operationId && requests.incrementAndGet() == count) reached.complete(Unit)
        }
        return reached
    }

    private fun runWithTimeout(block: suspend CoroutineScope.() -> Unit) =
        runBlocking { withTimeout(TEST_TIMEOUT_MS, block) }

    @Test
    fun `a song another host is about to download does not keep the pump spinning`() = runWithTimeout {
        val (first, second) = queue(2)
        val mayFinish = CompletableDeferred<Unit>()
        val host = host { _, request ->
            if (request.operationId == first) mayFinish.await()
            DownloadExecutionResult.Accepted
        }
        val giveUp = host.holdElsewhere(second)
        val spinning = onRequest(second, count = 10)

        val pump = async(Dispatchers.IO) { host.pump(context) }
        val spun = withTimeoutOrNull(WATCH_MS) { spinning.await() }
        giveUp()
        mayFinish.complete(Unit)

        assertNull("队列在等待期间反复请求同一首歌", spun)
        assertAllDownloaded(host, pump.await(), listOf(first, second))
    }

    @Test
    fun `songs behind a page whose last song another host held still get their turn`() = runWithTimeout {
        val window = resolveDownloadDispatchWindow(PARALLELISM)
        val operations = queue(window + 1)
        val contested = operations[window - 1]
        val mayFinishFirst = CompletableDeferred<Unit>()
        val mayFinish = CompletableDeferred<Unit>()
        val host = host { _, request ->
            (if (request.operationId == operations.first()) mayFinishFirst else mayFinish).await()
            DownloadExecutionResult.Accepted
        }
        val giveUp = host.holdElsewhere(contested)
        val refused = onRequest(contested, count = 1)

        val pump = async(Dispatchers.IO) { host.pump(context) }
        mayFinishFirst.complete(Unit)
        refused.await()
        delay(WATCH_MS)
        giveUp()
        mayFinish.complete(Unit)

        assertAllDownloaded(host, pump.await(), operations)
    }

    /** 泵说做完了就必须真的做完，没做完时要说还得再来一轮 */
    private suspend fun assertAllDownloaded(
        host: DefaultDownloadExecutionHost,
        firstResult: DownloadExecutionPumpResult,
        operations: List<String>
    ) {
        var result = firstResult
        repeat(3) { if (result != DownloadExecutionPumpResult.Completed) result = host.pump(context) }

        assertEquals(DownloadExecutionPumpResult.Completed, result)
        assertEquals(
            operations.associateWith { "COMPLETED" },
            operations.associateWith { store.currentState(context, it) }
        )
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
        const val WATCH_MS = 500L
        const val TEST_TIMEOUT_MS = 60_000L
    }
}
