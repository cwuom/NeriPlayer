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

    /** 队列选中 [contested] 之后，另一个后台宿主抢先开始下载它 */
    private fun CoroutineScope.takeOverWhenSelected(
        host: DefaultDownloadExecutionHost,
        contested: String,
        running: CompletableDeferred<Unit>,
        requests: AtomicInteger = AtomicInteger(),
        spinning: CompletableDeferred<Unit> = CompletableDeferred()
    ): CompletableDeferred<DownloadExecutionResult> {
        val outside = CompletableDeferred<DownloadExecutionResult>()
        testJournal.afterHostAdmission = { operationId ->
            if (operationId == contested) {
                when (requests.incrementAndGet()) {
                    1 -> {
                        launch(Dispatchers.IO) { outside.complete(host.execute(context, contested)) }
                        runBlocking { running.await() }
                    }
                    SPINNING_REQUESTS -> spinning.complete(Unit)
                }
            }
        }
        return outside
    }

    @Test
    fun `a song another host already downloads does not keep the pump spinning`() = runBlocking {
        val (first, second) = queue(2)
        val mayFinish = CompletableDeferred<Unit>()
        val secondRunning = CompletableDeferred<Unit>()
        val spinning = CompletableDeferred<Unit>()
        val host = host { _, request ->
            if (request.operationId == second) secondRunning.complete(Unit)
            mayFinish.await()
            DownloadExecutionResult.Accepted
        }
        val outside = takeOverWhenSelected(host, second, secondRunning, spinning = spinning)

        val pump = async(Dispatchers.IO) { host.pump(context) }
        val spun = withTimeoutOrNull(SPIN_WATCH_MS) { spinning.await() }
        mayFinish.complete(Unit)
        pump.await()

        assertNull("队列在等待期间反复请求同一首歌", spun)
        assertEquals(DownloadExecutionResult.Accepted, outside.await())
        assertEquals("COMPLETED", store.currentState(context, first))
        assertEquals("COMPLETED", store.currentState(context, second))
    }

    @Test
    fun `songs behind a page whose last song was taken by another host still get their turn`() = runBlocking {
        val window = resolveDownloadDispatchWindow(PARALLELISM)
        val operations = queue(window + 1)
        val contested = operations[window - 1]
        val contestedRunning = CompletableDeferred<Unit>()
        val mayGiveUp = CompletableDeferred<Unit>()
        val outsideGaveUp = CompletableDeferred<Unit>()
        val attempts = AtomicInteger()
        val host = host { _, request ->
            when {
                request.operationId != contested -> outsideGaveUp.await().let { DownloadExecutionResult.Accepted }
                attempts.incrementAndGet() == 1 -> {
                    contestedRunning.complete(Unit)
                    mayGiveUp.await()
                    DownloadExecutionResult.Retry
                }
                else -> DownloadExecutionResult.Accepted
            }
        }
        val outside = takeOverWhenSelected(host, contested, contestedRunning)

        val pump = async(Dispatchers.IO) { host.pump(context) }
        contestedRunning.await()
        delay(SPIN_WATCH_MS)
        mayGiveUp.complete(Unit)
        assertEquals(DownloadExecutionResult.Retry, outside.await())
        outsideGaveUp.complete(Unit)
        var result = pump.await()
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
        const val SPINNING_REQUESTS = 10
        const val SPIN_WATCH_MS = 500L
    }
}
