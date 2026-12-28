package moe.ouom.neriplayer.core.download.execution

import moe.ouom.neriplayer.core.download.execution.persistence.canStartBatchForCurrentNetworkImpl
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchEntity
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchState
import org.junit.Assert.assertFalse
import org.junit.Test

class DownloadBatchClearingContractTest {
    @Test
    fun `clearing batch cannot start or accept network continuation`() {
        val batch = DownloadBatchEntity(
            batchId = "batch-clearing",
            generation = 1L,
            totalCount = 1,
            stateBits = DownloadBatchState.OPEN or DownloadBatchState.CLEARING,
            clearEpoch = 1L,
            networkGeneration = null,
            updatedAtMs = 0L,
            createdAtMs = 0L
        )

        assertFalse(
            canStartBatchForCurrentNetworkImpl(
                batch = batch,
                currentNetworkGeneration = null
            )
        )
    }
}
