package moe.ouom.neriplayer.core.download.execution

import moe.ouom.neriplayer.core.download.execution.uidt.UidtJobCompletionGate
import moe.ouom.neriplayer.core.download.execution.uidt.UidtStopAction
import moe.ouom.neriplayer.core.download.execution.uidt.UidtStopCoordinator
import moe.ouom.neriplayer.core.download.execution.uidt.UidtStopRequest
import android.content.Context
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

class UidtStopCoordinatorTest {
    @Test
    fun `coordinator converges stop requests off caller thread in FIFO order`() {
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "uidt-stop-coordinator-test")
        }
        val dispatcher = executor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val callerThread = Thread.currentThread()
        val observed = ConcurrentLinkedQueue<Pair<UidtStopAction, Thread>>()
        val completed = CountDownLatch(2)
        val context = mock(Context::class.java)
        val coordinator = UidtStopCoordinator(
            scope = scope,
            converge = { request ->
                observed += request.action to Thread.currentThread()
                completed.countDown()
            }
        )

        try {
            assertTrue(
                coordinator.enqueue(
                    UidtStopRequest(
                        context = context,
                        operationId = "operation-system-stop",
                        action = UidtStopAction.RETRY_WITHOUT_CANCELLING_BACKENDS,
                        preventReschedule = false
                    )
                )
            )
            assertTrue(
                coordinator.enqueue(
                    UidtStopRequest(
                        context = context,
                        operationId = "operation-user-stop",
                        action = UidtStopAction.STOP_AND_CANCEL_BACKENDS,
                        preventReschedule = true
                    )
                )
            )
            assertTrue(completed.await(5, TimeUnit.SECONDS))
            assertEquals(
                listOf(
                    UidtStopAction.RETRY_WITHOUT_CANCELLING_BACKENDS,
                    UidtStopAction.STOP_AND_CANCEL_BACKENDS
                ),
                observed.map { observation -> observation.first }
            )
            assertTrue(observed.all { (_, executionThread) -> executionThread !== callerThread })
        } finally {
            scope.cancel()
            dispatcher.close()
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow()
            }
        }
    }

    @Test
    fun `scheduler stop suppresses a late jobFinished callback`() {
        val gate = UidtJobCompletionGate()

        assertTrue(gate.shouldReportCompletion())
        gate.markSchedulerStopped()
        assertFalse(gate.shouldReportCompletion())
    }
}
