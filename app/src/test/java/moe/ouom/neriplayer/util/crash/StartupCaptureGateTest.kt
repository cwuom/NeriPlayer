package moe.ouom.neriplayer.util.crash

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StartupCaptureGateTest {
    private val gate = StartupCaptureGate()

    private fun TestScope.captureScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler) + CoroutineExceptionHandler { _, _ -> })

    @Test
    fun `readers pass straight through when no capture was scheduled`() = runTest {
        assertTrue(gate.await(timeoutMs = 0L))
    }

    @Test
    fun `capture runs only after startup and readers wait for it`() = runTest {
        val startup = CompletableDeferred<Unit>()
        var captured = 0
        gate.launch(captureScope(), shouldCapture = { true }, awaitStartup = { startup.await() }, capture = { captured++ })
        val reader = async { gate.await(timeoutMs = 60_000L) }
        runCurrent()

        assertEquals("capture must wait for the first interactive frame", 0, captured)
        assertFalse(reader.isCompleted)

        startup.complete(Unit)
        runCurrent()

        assertEquals(1, captured)
        assertTrue(reader.await())
    }

    @Test
    fun `nothing to capture skips the startup wait`() = runTest {
        var startupAwaited = false
        var captured = false
        gate.launch(
            captureScope(),
            shouldCapture = { false },
            awaitStartup = { startupAwaited = true },
            capture = { captured = true }
        )
        runCurrent()

        assertFalse(startupAwaited)
        assertFalse(captured)
        assertTrue(gate.await(timeoutMs = 0L))
    }

    @Test
    fun `a failing capture still releases the readers`() = runTest {
        gate.launch(captureScope(), shouldCapture = { true }, awaitStartup = {}, capture = { error("boom") })
        runCurrent()

        assertTrue(gate.await(timeoutMs = 0L))
    }

    @Test
    fun `readers give up after the timeout instead of blocking startup dialogs`() = runTest {
        gate.launch(
            captureScope(),
            shouldCapture = { true },
            awaitStartup = { CompletableDeferred<Unit>().await() },
            capture = {}
        )
        val reader = async { gate.await(timeoutMs = 10_000L) }
        advanceTimeBy(10_001L)

        assertFalse(reader.await())
    }
}
