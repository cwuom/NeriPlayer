package moe.ouom.neriplayer.core.download.manager.commit

import android.content.Context
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class TerminalTemporaryWriteCleanupSchedulerTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Test
    fun `a failed journal commit is retried without another request`() = runTest {
        val cleanup = TerminalCleanupFixture(context, this)
        cleanup.record(failFirstCommit = true)

        cleanup.artifacts.scheduleFinalizedTemporaryWriteCleanup(cleanup.context, listOf("song.mp3"))
        cleanup.awaitCleanup()

        assertEquals(TERMINAL_TEMPORARY_WRITE_CLEANUP_COALESCE_MS + 1_000L, testScheduler.currentTime)
        assertTrue(cleanup.pendingNames().isEmpty())
    }

    @Test
    fun `an unavailable root keeps its journal entry without starting a retry timer`() = runTest {
        val cleanup = TerminalCleanupFixture(context, this)
        cleanup.record(root = "unresolved")

        cleanup.artifacts.scheduleFinalizedTemporaryWriteCleanup(cleanup.context, listOf("song.mp3"))
        cleanup.awaitCleanup()

        assertEquals(TERMINAL_TEMPORARY_WRITE_CLEANUP_COALESCE_MS, testScheduler.currentTime)
        assertEquals(listOf("song.mp3"), cleanup.pendingNames())
    }

    @Test
    @OptIn(InternalCoroutinesApi::class)
    fun `another cleanup can be queued immediately during retry backoff`() = runTest {
        val clock = StandardTestDispatcher(testScheduler)
        lateinit var cleanup: TerminalCleanupFixture
        var acceptedDuringBackoff = false
        // 存储在 IO 线程执行，等退避计时真正开始再尝试入队
        val dispatcher = object : CoroutineDispatcher(), Delay by clock {
            override fun dispatch(context: CoroutineContext, block: Runnable) = clock.dispatch(context, block)

            override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
                if (timeMillis == 1_000L) {
                    val enqueue = launch(start = CoroutineStart.UNDISPATCHED) {
                        cleanup.state.enqueue(listOf("next.mp3")) { error("Expected an active cleanup") }
                    }
                    acceptedDuringBackoff = enqueue.isCompleted
                }
                clock.scheduleResumeAfterDelay(timeMillis, continuation)
            }
        }
        cleanup = TerminalCleanupFixture(context, CoroutineScope(coroutineContext + dispatcher))
        cleanup.record(failFirstCommit = true)
        cleanup.artifacts.scheduleFinalizedTemporaryWriteCleanup(cleanup.context, listOf("song.mp3"))
        cleanup.awaitCleanup()

        assertTrue(acceptedDuringBackoff)
        assertTrue(cleanup.pendingNames().isEmpty())
    }
}
