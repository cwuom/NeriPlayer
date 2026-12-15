package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.download.execution.persistence.OperationIdentity
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadTask

internal data class DownloadClearSettlement(
    val activeSongKeys: Set<String>,
    val activeOperationIds: Set<String>,
    val batchJobsSettled: Boolean,
    val residualWorkingSongKeys: Set<String> = emptySet(),
    val residualPendingArtifactSongKeys: Set<String> = emptySet(),
    val residualPendingArtifactCount: Int = 0,
    val providerCleanupInFlight: Boolean = false
) {
    val isSettled: Boolean
        get() = activeSongKeys.isEmpty() &&
            activeOperationIds.isEmpty() &&
            batchJobsSettled &&
            residualWorkingSongKeys.isEmpty() &&
            residualPendingArtifactCount <= 0 &&
            !providerCleanupInFlight
}

internal data class CancelledPendingCleanupOutcome(
    val residualSongKeys: Set<String> = emptySet(),
    val failedCount: Int = 0
)

internal data class DownloadTaskCancellationEntry(
    val songKey: String,
    val task: DownloadTask?,
    val cancellationGeneration: Long?,
    val operationIds: Set<String> = emptySet()
)

internal data class DownloadClearOwnershipCapture(
    val operationIdentities: List<OperationIdentity>,
    val pendingWorkingDownloads: List<PendingResumableDownload>
) {
    val operationIds: Set<String>
        get() = operationIdentities.mapTo(linkedSetOf()) { it.operationId }

    val stableKeys: Set<String>
        get() = buildSet {
            operationIdentities.forEach { identity ->
                add(identity.stableKey)
            }
            pendingWorkingDownloads.forEach { entry ->
                add(entry.song.stableKey())
            }
        }
}
