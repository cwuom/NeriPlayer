package moe.ouom.neriplayer.core.download.execution

import moe.ouom.neriplayer.core.download.execution.retry.isRetryDeadlineReady
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadOperationPaginationContractTest {
    @Test
    fun `retry deadline is inclusive and missing deadline stays immediately ready`() {
        assertTrue(isRetryDeadlineReady(null, 1_000L))
        assertTrue(isRetryDeadlineReady(1_000L, 1_000L))
        assertFalse(isRetryDeadlineReady(1_001L, 1_000L))
    }
}
