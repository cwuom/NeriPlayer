package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.download.policy.runBoundedDownloadCancellationCleanup
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds

class DownloadTaskBatchCancellationPolicyTest {
    @Test
    fun `bounded cleanup never exceeds its worker limit`() = runBlocking {
        val activeWorkers = AtomicInteger(0)
        val maximumWorkers = AtomicInteger(0)
        val completedItems = AtomicInteger(0)

        runBoundedDownloadCancellationCleanup(
            items = (1..40).toList(),
            parallelism = 4
        ) {
            val active = activeWorkers.incrementAndGet()
            maximumWorkers.updateAndGet { current -> maxOf(current, active) }
            try {
                delay(5.milliseconds)
                completedItems.incrementAndGet()
            } finally {
                activeWorkers.decrementAndGet()
            }
        }

        assertEquals(40, completedItems.get())
        assertTrue(maximumWorkers.get() in 2..4)
    }
}
