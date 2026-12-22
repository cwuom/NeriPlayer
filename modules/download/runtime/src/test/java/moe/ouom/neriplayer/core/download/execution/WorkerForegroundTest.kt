package moe.ouom.neriplayer.core.download.execution

import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.download.execution.worker.DownloadPumpScheduleCoordinator
import moe.ouom.neriplayer.core.download.execution.worker.awaitImmediateRelease
import moe.ouom.neriplayer.core.download.execution.worker.enterForegroundIfAllowed
import moe.ouom.neriplayer.core.download.execution.worker.immediatePumpNeedsForeground
import moe.ouom.neriplayer.data.model.download.DownloadExecutionPumpResult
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
    fun `only systems without user initiated transfer jobs need the foreground guard`() {
        assertTrue(immediatePumpNeedsForeground(Build.VERSION_CODES.P))
        assertTrue(immediatePumpNeedsForeground(Build.VERSION_CODES.TIRAMISU))
        assertFalse(immediatePumpNeedsForeground(Build.VERSION_CODES.UPSIDE_DOWN_CAKE))
    }

    @Test
    fun `the guard holds the foreground until the in process pump finishes`() = runTest {
        val coordinator = DownloadPumpScheduleCoordinator()
        val generation = checkNotNull(coordinator.reserveImmediate())
        assertTrue(coordinator.markWorkEnqueueStarted(generation))
        assertFalse(coordinator.claimWorker(generation))
        val guard = launch { coordinator.awaitImmediateRelease(generation) }

        advanceTimeBy(60_000L)
        assertTrue(guard.isActive)
        coordinator.completeImmediate(generation, DownloadExecutionPumpResult.Completed)
        advanceTimeBy(1_000L)
        runCurrent()
        assertTrue(guard.isCompleted)
    }
}
