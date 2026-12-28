package moe.ouom.neriplayer.core.download.storage.queue

import moe.ouom.neriplayer.architecture.RefactoredSourceFamilyResolver.sourceFamilyFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadRecoveryRoomStoreRuntimeCharacterizationTest {
    @Test
    fun recovery_facade_does_not_expose_legacy_cancelled_key_api() {
        val source = sourceFamilyFile(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/storage/recovery/" +
                "ManagedDownloadRecoveryFiles.kt"
        ).readText()

        listOf(
            "markCancelledDownloadKeys",
            "listCancelledDownloadKeys",
            "removeCancelledDownloadKeys",
            "discardCancelledDownloadKeys",
            "clearCancelledDownloadKeys"
        ).forEach { methodName ->
            assertFalse(
                "recovery facade must not reintroduce stable-key cancellation state",
                source.contains("fun $methodName(")
            )
        }
    }

    @Test
    fun production_recovery_has_no_legacy_file_mutation_api() {
        listOf(
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/storage/queue/ManagedDownloadQueueStore.kt",
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/storage/recovery/" +
                "ManagedDownloadRecoveryFiles.kt",
            "modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/ManagedDownloadStorage.kt"
        ).forEach { path ->
            val source = sourceFamilyFile(path).readText()
            assertFalse(
                "$path must not expose legacy queue file writers",
                source.contains("upsertPendingDownloadQueueInFile") ||
                    source.contains("removePendingDownloadQueueEntriesFromFile") ||
                    source.contains("clearPendingDownloadQueueFile") ||
                    source.contains("markCancelledDownloadKeysInFile") ||
                    source.contains("removeCancelledDownloadKeysFromFile") ||
                    source.contains("clearCancelledDownloadKeysFile")
            )
        }
    }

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
