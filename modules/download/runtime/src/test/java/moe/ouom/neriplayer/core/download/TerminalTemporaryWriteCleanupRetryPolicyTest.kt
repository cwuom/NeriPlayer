package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.download.policy.TerminalTemporaryWriteCleanupRetryPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TerminalTemporaryWriteCleanupRetryPolicyTest {
    @Test
    fun `failed terminal cleanup uses bounded exponential backoff`() {
        assertEquals(
            listOf(1_000L, 2_000L, 4_000L, 8_000L),
            (1..TerminalTemporaryWriteCleanupRetryPolicy.MAX_FAILED_ATTEMPTS).map {
                TerminalTemporaryWriteCleanupRetryPolicy.delayMsForFailedAttempt(it)
            }
        )
        assertNull(TerminalTemporaryWriteCleanupRetryPolicy.delayMsForFailedAttempt(0))
        assertNull(
            TerminalTemporaryWriteCleanupRetryPolicy.delayMsForFailedAttempt(
                TerminalTemporaryWriteCleanupRetryPolicy.MAX_FAILED_ATTEMPTS + 1
            )
        )
    }
}
