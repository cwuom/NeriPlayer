package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.download.manager.facade.isBatchWaitingOperationReadableImpl
import moe.ouom.neriplayer.core.download.manager.facade.resolveBatchWaitingOperationStableKeyImpl
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.core.download.presentation.BatchOperationScheduleAction
import moe.ouom.neriplayer.core.download.presentation.resolveBatchOperationScheduleAction
import moe.ouom.neriplayer.core.download.presentation.resolveDownloadPreserveStaging
import moe.ouom.neriplayer.core.download.presentation.selectBatchArtifactLeaseForCancellation
import moe.ouom.neriplayer.core.download.presentation.selectBatchDownloadCandidates
import moe.ouom.neriplayer.core.download.presentation.shouldPreserveBatchPreparationForHandedOffOperation
import moe.ouom.neriplayer.core.download.presentation.shouldRehandoffRecoveredDownloadOperation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey

class BatchDownloadOperationRecoveryTest {
    @Test
    fun `three selected songs remain three batch candidates when none is active`() {
        val songs = (1L..3L).map { id -> song(id) }

        assertEquals(
            songs,
            selectBatchDownloadCandidates(
                songs = songs,
                inFlightSongKeys = emptySet()
            )
        )
    }

    @Test
    fun `batch keeps every selected song except a truly in flight operation`() {
        val songs = (1L..3L).map { id -> song(id) }

        val candidates = selectBatchDownloadCandidates(
            songs = songs + songs.first(),
            inFlightSongKeys = setOf(songs[1].stableKey())
        )

        assertEquals(listOf(songs[0], songs[2]), candidates)
    }

    @Test
    fun `newly persisted waiting request remains readable before metadata reload`() {
        val request = DownloadExecutionRequest(
            operationId = "operation-new-batch",
            song = song(11L)
        )

        val stableKey = resolveBatchWaitingOperationStableKeyImpl(
            directRequest = request,
            metadataStableKey = null,
            identityStableKey = request.song.stableKey()
        )

        assertEquals(request.song.stableKey(), stableKey)
        assertTrue(
            isBatchWaitingOperationReadableImpl(
                directRequest = request,
                metadataAvailable = false,
                stableKey = stableKey,
                identityStableKey = request.song.stableKey()
            )
        )
    }

    @Test
    fun `metadata fallback keeps a recovered waiting request readable`() {
        val stableKey = song(12L).stableKey()

        assertEquals(
            stableKey,
            resolveBatchWaitingOperationStableKeyImpl(
                directRequest = null,
                metadataStableKey = stableKey,
                identityStableKey = stableKey
            )
        )
        assertTrue(
            isBatchWaitingOperationReadableImpl(
                directRequest = null,
                metadataAvailable = true,
                stableKey = stableKey,
                identityStableKey = stableKey
            )
        )
    }

    @Test
    fun `identity alone does not promote an unreadable waiting request`() {
        val stableKey = song(13L).stableKey()

        assertEquals(
            stableKey,
            resolveBatchWaitingOperationStableKeyImpl(
                directRequest = null,
                metadataStableKey = null,
                identityStableKey = stableKey
            )
        )
        assertFalse(
            isBatchWaitingOperationReadableImpl(
                directRequest = null,
                metadataAvailable = false,
                stableKey = stableKey,
                identityStableKey = stableKey
            )
        )
    }

    @Test
    fun `recoverable operation rescheduling excludes live and user stopped hosts`() {
        assertTrue(
            shouldRehandoffRecoveredDownloadOperation(
                operationState = "RUNNING",
                requestMatchesSong = true,
                isExecuting = false,
                isStoppedByUser = false
            )
        )
        assertTrue(
            shouldRehandoffRecoveredDownloadOperation(
                operationState = "QUEUED",
                requestMatchesSong = true,
                isExecuting = false,
                isStoppedByUser = false
            )
        )
        assertTrue(
            !shouldRehandoffRecoveredDownloadOperation(
                operationState = "RUNNING",
                requestMatchesSong = true,
                isExecuting = true,
                isStoppedByUser = false
            )
        )
        assertTrue(
            !shouldRehandoffRecoveredDownloadOperation(
                operationState = "RUNNING",
                requestMatchesSong = true,
                isExecuting = false,
                isStoppedByUser = true
            )
        )
        assertTrue(
            !shouldRehandoffRecoveredDownloadOperation(
                operationState = "STOPPED",
                requestMatchesSong = true,
                isExecuting = false,
                isStoppedByUser = false
            )
        )
        assertTrue(
            !shouldRehandoffRecoveredDownloadOperation(
                operationState = "RUNNING",
                requestMatchesSong = false,
                isExecuting = false,
                isStoppedByUser = false
            )
        )
    }

    @Test
    fun `startup recovery preserves staging while a fresh batch starts clean`() {
        assertTrue(
            resolveDownloadPreserveStaging(
                persistedPreserveStaging = false,
                preserveRequested = true
            )
        )
        assertTrue(
            !resolveDownloadPreserveStaging(
                persistedPreserveStaging = false,
                preserveRequested = false
            )
        )
        assertTrue(
            resolveDownloadPreserveStaging(
                persistedPreserveStaging = true,
                preserveRequested = false
            )
        )
    }

    @Test
    fun `retryable and queued operations schedule while running is handed off`() {
        assertEquals(
            BatchOperationScheduleAction.SCHEDULE,
            resolveBatchOperationScheduleAction("RETRYABLE", requestMatchesSong = true)
        )
        assertEquals(
            BatchOperationScheduleAction.SCHEDULE,
            resolveBatchOperationScheduleAction("QUEUED", requestMatchesSong = true)
        )
        assertEquals(
            BatchOperationScheduleAction.HANDED_OFF,
            resolveBatchOperationScheduleAction("RUNNING", requestMatchesSong = true)
        )
        assertEquals(
            BatchOperationScheduleAction.SCHEDULE,
            resolveBatchOperationScheduleAction(
                operationState = "RUNNING",
                requestMatchesSong = true,
                isExecuting = false
            )
        )
        assertEquals(
            BatchOperationScheduleAction.INVALID,
            resolveBatchOperationScheduleAction("RUNNING", requestMatchesSong = false)
        )
        listOf("CANCEL_REQUESTED", "CANCELLED", "STOPPED").forEach { state ->
            assertEquals(
                BatchOperationScheduleAction.RELEASE,
                resolveBatchOperationScheduleAction(state, requestMatchesSong = true)
            )
        }
        assertEquals(
            BatchOperationScheduleAction.INVALID,
            resolveBatchOperationScheduleAction(null, requestMatchesSong = false)
        )
    }

    @Test
    fun `batch preparation preserves an attempt that becomes in flight`() {
        listOf(
            "RUNNING",
            "COMMITTING",
            "CORE_COMMITTED",
            "ASSETS_ENRICHING",
            "DEGRADED_COMPLETE"
        ).forEach { state ->
            assertTrue(
                shouldPreserveBatchPreparationForHandedOffOperation(
                    operationState = state,
                    requestMatchesSong = true,
                    attemptId = 42L,
                    requestGenerationCurrent = true
                )
            )
        }
        assertFalse(
            shouldPreserveBatchPreparationForHandedOffOperation(
                operationState = "QUEUED",
                requestMatchesSong = true,
                attemptId = 42L,
                requestGenerationCurrent = true
            )
        )
        assertFalse(
            shouldPreserveBatchPreparationForHandedOffOperation(
                operationState = "RUNNING",
                requestMatchesSong = true,
                attemptId = null,
                requestGenerationCurrent = true
            )
        )
        assertFalse(
            shouldPreserveBatchPreparationForHandedOffOperation(
                operationState = "RUNNING",
                requestMatchesSong = true,
                attemptId = 42L,
                requestGenerationCurrent = false
            )
        )
        assertFalse(
            shouldPreserveBatchPreparationForHandedOffOperation(
                operationState = "RUNNING",
                requestMatchesSong = true,
                attemptId = 42L,
                requestGenerationCurrent = true,
                isExecuting = false
            )
        )
    }

    @Test
    fun `cancel before host handoff releases only the captured artifact lease`() {
        assertEquals(
            "old-operation",
            selectBatchArtifactLeaseForCancellation(
                handedOff = false,
                capturedLeaseId = "old-operation"
            )
        )
        assertEquals(
            null,
            selectBatchArtifactLeaseForCancellation(
                handedOff = true,
                capturedLeaseId = "old-operation"
            )
        )
        assertEquals(
            null,
            selectBatchArtifactLeaseForCancellation(
                handedOff = false,
                capturedLeaseId = null
            )
        )
    }

    private fun song(id: Long): SongItem {
        return SongItem(
            id = id,
            name = "Song $id",
            artist = "Artist",
            album = "Album",
            albumId = 0L,
            durationMs = 1_000L,
            coverUrl = null
        )
    }
}
