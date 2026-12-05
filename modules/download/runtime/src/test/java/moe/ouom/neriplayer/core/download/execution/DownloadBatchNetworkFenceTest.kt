package moe.ouom.neriplayer.core.download.execution

import moe.ouom.neriplayer.core.download.execution.persistence.canStartBatchForCurrentNetworkImpl
import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.sourceFamilyFile
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionNetworkPolicyCache
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchEntity
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadBatchNetworkFenceTest {
    @Test
    fun `accepted batch consent survives network generation changes while waiting stays blocked`() {
        val allowed = batch(
            stateBits = DownloadBatchState.OPEN or DownloadBatchState.USER_MOBILE_ALLOWED,
            networkGeneration = 7L
        )
        assertTrue(canStartBatchForCurrentNetworkImpl(allowed, 7L))
        assertTrue(canStartBatchForCurrentNetworkImpl(allowed, 8L))
        assertTrue(canStartBatchForCurrentNetworkImpl(allowed, null))
        assertFalse(canStartBatchForCurrentNetworkImpl(allowed, -1L))

        val waiting = batch(
            stateBits = DownloadBatchState.OPEN or DownloadBatchState.NETWORK_WAIT,
            networkGeneration = 7L
        )
        assertFalse(canStartBatchForCurrentNetworkImpl(waiting, 7L))
    }

    @Test
    fun `room start keeps the network generation fence inside its transaction`() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/execution/persistence/" +
                "DownloadExecutionRoomWriteStore.kt"
        ).readText()
        val tryStartBody = methodBody(source, "tryStart")
        val fenceIndex = tryStartBody.indexOf("canStartBatchForCurrentNetworkImpl(")
        val transitionIndex = tryStartBody.indexOf("dao.transitionState(", fenceIndex)

        assertTrue(source.contains("currentNetworkGeneration: Long? = null"))
        assertTrue(tryStartBody.contains("return database.withTransaction"))
        assertTrue(tryStartBody.contains("findBatch(batchId, batchGeneration)"))
        assertTrue(fenceIndex >= 0)
        assertTrue(transitionIndex > fenceIndex)
    }

    @Test
    fun `confirmed Wi-Fi bulk release clears wait without revoking batch consent`() {
        val source = sourceFamilyFile(
            "modules/database/src/main/java/moe/ouom/neriplayer/data/local/database/dao/DownloadBatchDao.kt"
        ).readText()
        val releaseQuery = source.substringBefore(
            "suspend fun clearAllOpenNetworkPolicyFencesAtOrBeforeGeneration"
        ).substringAfterLast("@Query(")

        assertTrue(releaseQuery.contains("DownloadBatchState.NETWORK_WAIT"))
        assertFalse(releaseQuery.contains("DownloadBatchState.USER_MOBILE_ALLOWED"))
        assertTrue(releaseQuery.contains("network_generation <= :networkGeneration"))
        assertTrue(releaseQuery.contains("DownloadBatchState.CLEARING"))
    }

    @Test
    fun `network policy cache never lets an older payload replace a newer one`() {
        val cache = DownloadExecutionNetworkPolicyCache()
        val operationId = "network-policy-cache-test"

        cache.put(
            operationId = operationId,
            requiresWifiNetwork = true,
            updatedAtMs = 20L
        )
        cache.put(
            operationId = operationId,
            requiresWifiNetwork = false,
            updatedAtMs = 19L
        )

        assertEquals(
            true,
            cache.get(operationId)
        )

        cache.put(
            operationId = operationId,
            requiresWifiNetwork = false,
            updatedAtMs = 21L
        )
        assertEquals(
            false,
            cache.get(operationId)
        )
    }

    private fun batch(
        stateBits: Int,
        networkGeneration: Long?
    ): DownloadBatchEntity {
        return DownloadBatchEntity(
            batchId = "batch-network-fence",
            generation = 1L,
            totalCount = 1,
            stateBits = stateBits,
            clearEpoch = 0L,
            networkGeneration = networkGeneration,
            updatedAtMs = 0L,
            createdAtMs = 0L
        )
    }

    private fun methodBody(source: String, methodName: String): String =
        moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.functionBody(
            source = source,
            methodName = methodName
        )
}
