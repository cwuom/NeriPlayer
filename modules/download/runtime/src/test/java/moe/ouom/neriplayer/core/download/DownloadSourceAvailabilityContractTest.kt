package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.download.policy.shouldForceFreshStartStorageScan
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadSourceAvailabilityContractTest {

    @Test
    fun `batch fresh start reuses one storage snapshot while single download refreshes`() {
        assertFalse(shouldForceFreshStartStorageScan(isBatchOperation = true))
        assertTrue(shouldForceFreshStartStorageScan(isBatchOperation = false))
    }
}
