package moe.ouom.neriplayer.core.download.execution

import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.execution.worker.DownloadPumpScheduleCoordinator
import moe.ouom.neriplayer.core.download.execution.worker.InProcessTransfers
import moe.ouom.neriplayer.core.download.execution.worker.awaitImmediateRelease
import moe.ouom.neriplayer.core.download.execution.worker.enterForegroundIfAllowed
import moe.ouom.neriplayer.core.download.execution.worker.needsForegroundGuard
import moe.ouom.neriplayer.data.model.download.DownloadExecutionPumpResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WorkerForegroundTest {
    @Test
    fun `a refused foreground start keeps the work running while cancellation still stops it`() = runTest {
        assertTrue(enterForegroundIfAllowed {})
        assertFalse(enterForegroundIfAllowed { throw IllegalStateException("not allowed from background") })
        assertTrue(
            runCatching { enterForegroundIfAllowed { throw CancellationException("stopped") } }
                .exceptionOrNull() is CancellationException
        )
        assertTrue(
            runCatching { enterForegroundIfAllowed { throw SecurityException("missing permission") } }
                .exceptionOrNull() is SecurityException
        )
    }

    @Test
    fun `older systems guard the foreground at once and never look for transfer jobs`() = runTest {
        val pump = runningPump()
        listOf(Build.VERSION_CODES.P, Build.VERSION_CODES.TIRAMISU).forEach { sdkInt ->
            assertTrue(pump.coordinator.needsForegroundGuard(pump.generation, sdkInt) { error("no such job here") })
        }
        assertEquals(0L, currentTime)
        pump.coordinator.completeImmediate(pump.generation, DownloadExecutionPumpResult.Completed)
        assertFalse(pump.coordinator.needsForegroundGuard(pump.generation, Build.VERSION_CODES.P) { false })
    }

    @Test
    fun `newer systems guard the foreground only when no transfer job shows up`() = runTest {
        val sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        val pump = runningPump()
        assertTrue(pump.coordinator.needsForegroundGuard(pump.generation, sdkInt) { false })
        assertEquals(3_000L, currentTime)

        val finished = async { pump.coordinator.needsForegroundGuard(pump.generation, sdkInt) { false } }
        advanceTimeBy(300L)
        pump.coordinator.completeImmediate(pump.generation, DownloadExecutionPumpResult.Completed)
        assertFalse(finished.await())
    }

    @Test
    fun `a transfer job for one song does not end the watch over the others`() = runTest {
        val sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        val pump = runningPump()
        var ownTransfers = false
        val guard = async {
            pump.coordinator.needsForegroundGuard(pump.generation, sdkInt, { ownTransfers }) { true }
        }
        advanceTimeBy(60_000L)
        assertTrue(guard.isActive)

        ownTransfers = true
        assertTrue(guard.await())
    }

    @Test
    fun `transfers run by the pump itself are counted while they run`() = runTest {
        assertFalse(InProcessTransfers.any)
        InProcessTransfers.track { assertTrue(InProcessTransfers.any) }
        assertTrue(runCatching { InProcessTransfers.track { error("broken") } }.isFailure)
        assertFalse(InProcessTransfers.any)
    }

    private class RunningPump(val coordinator: DownloadPumpScheduleCoordinator, val generation: Long)

    private fun runningPump(): RunningPump {
        val coordinator = DownloadPumpScheduleCoordinator()
        val generation = checkNotNull(coordinator.reserveImmediate())
        assertTrue(coordinator.markWorkEnqueueStarted(generation))
        assertFalse(coordinator.claimWorker(generation))
        return RunningPump(coordinator, generation)
    }

    @Test
    fun `the guard holds the foreground until the in process pump finishes`() = runTest {
        val pump = runningPump()
        val guard = launch { pump.coordinator.awaitImmediateRelease(pump.generation) }

        advanceTimeBy(60_000L)
        assertTrue(guard.isActive)
        pump.coordinator.completeImmediate(pump.generation, DownloadExecutionPumpResult.Completed)
        advanceTimeBy(1_000L)
        runCurrent()
        assertTrue(guard.isCompleted)
    }
}
