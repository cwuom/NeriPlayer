package moe.ouom.neriplayer.core.download.storage.queue

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadRecoveryRoomStoreRuntimeCharacterizationTest {
    @Test
    fun `only an explicit user clear suppresses a legacy queue import`() {
        assertTrue(
            isLegacyQueueImportSuppressed(DownloadRecoveryRoomStore.USER_CLEARED_STATE)
        )
        assertFalse(
            isLegacyQueueImportSuppressed(DownloadRecoveryRoomStore.ROOM_PRIMARY_STATE)
        )
        assertFalse(isLegacyQueueImportSuppressed(null))
    }

    @Test
    fun `waiting operation identity changes with the clear epoch`() {
        val firstEpoch = DownloadRecoveryRoomStore.waitingStorageMutationOperationId(
            libraryId = "library",
            stableKey = "netease:42",
            clearEpoch = 1L
        )
        val sameEpoch = DownloadRecoveryRoomStore.waitingStorageMutationOperationId(
            libraryId = "library",
            stableKey = "netease:42",
            clearEpoch = 1L
        )
        val nextEpoch = DownloadRecoveryRoomStore.waitingStorageMutationOperationId(
            libraryId = "library",
            stableKey = "netease:42",
            clearEpoch = 2L
        )

        assertEquals(firstEpoch, sameEpoch)
        assertNotEquals(firstEpoch, nextEpoch)
    }
}
