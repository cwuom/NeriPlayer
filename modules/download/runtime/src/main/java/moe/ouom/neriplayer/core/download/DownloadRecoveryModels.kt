package moe.ouom.neriplayer.core.download

import java.io.File
import moe.ouom.neriplayer.core.download.policy.PendingDownloadRecoveryCandidate
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata

internal data class CoreRecoveryAudioCandidate(
    val audio: StoredEntry,
    val metadata: DownloadedAudioMetadata?,
    val operationMatches: Boolean,
    val identityMatches: Boolean
)

internal data class FinalizationRecoverySnapshotCache(
    val cacheKey: String,
    val snapshot: DownloadLibrarySnapshot?,
    val loadedAtElapsedMs: Long,
    val forceRefreshed: Boolean
)

internal data class FinalizedManagedAudioSnapshot(
    val snapshot: DownloadLibrarySnapshot,
    val audio: StoredEntry,
    val metadata: DownloadedAudioMetadata
)

internal data class PlayableManagedAudioSnapshot(
    val snapshot: DownloadLibrarySnapshot,
    val audio: StoredEntry,
    val metadata: DownloadedAudioMetadata?
) {
    val reference: String?
        get() = ManagedDownloadStorage.resolveStoredEntryPlaybackUri(
            entry = audio,
            allowPending = audio.isPendingAudioWrite
        )
}

internal data class FinalizedDownloadedAudioProbe(
    val readable: Boolean,
    val durationMs: Long?
)

internal data class PendingDownloadRecoveryPlan(
    val pendingQueuedDownloads: List<PendingDownloadQueueEntry>,
    val pendingDownloads: List<PendingResumableDownload>,
    val recoveryCandidates: List<PendingDownloadRecoveryCandidate>,
    val recoveryCandidateKeys: Set<String>,
    val resumableSongs: List<SongItem>,
    val directSettlements: List<PendingDownloadRecoveryDirectSettlement>,
    val settledSongKeys: Set<String>,
    val settledOperationIds: Set<String>,
    val workingFilesToDelete: List<File>,
    val explicitResumeKeys: Set<String>,
    val durableInFlightRequests: List<DownloadExecutionRequest>
)

internal data class PendingDownloadRecoveryDirectSettlement(
    val song: SongItem,
    val operationId: String,
    val attemptId: Long?,
    val workingFile: File?
)

internal data class RecoveryDirectSettlementResult(
    val settledSongKeys: Set<String>,
    val settledOperationIds: Set<String>,
    val failedSongKeys: Set<String>
)
