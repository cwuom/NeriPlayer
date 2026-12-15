package moe.ouom.neriplayer.core.download

import kotlinx.coroutines.Job
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogDelta
import moe.ouom.neriplayer.core.download.cleanup.DownloadedSongDeleteVisibility
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexRebuildToken
import moe.ouom.neriplayer.data.model.download.DownloadedSong

internal data class DownloadedSongDeleteSession(
    val deleteId: Long,
    val targetSongs: List<DownloadedSong>,
    val previousSongs: List<DownloadedSong>,
    val deletionKeys: Set<String>,
    val visibilityToken: DownloadedSongDeleteVisibility.Token,
    val clearJob: Job?,
    val fullLibraryDelete: Boolean,
    val deleteIntentDurable: Boolean
)

enum class DownloadedSongMetadataSyncOutcome {
    SUCCESS,
    NOT_DOWNLOADED,
    FAILED
}

internal data class DownloadedPlaybackResolution(
    val snapshot: DownloadLibrarySnapshot?,
    val audio: StoredEntry?,
    val reference: String
)

internal data class DownloadedSongReferenceProbe(
    val reference: String? = null,
    val sawMissing: Boolean = false,
    val sawUncertain: Boolean = false
)

internal enum class MetadataPostProcessingResult {
    EMBEDDED_VERIFIED,
    UNSUPPORTED_CONTAINER,
    RETRYABLE_FAILURE
}

internal enum class CatalogPublishMode {
    FULL,
    DELTA
}

internal data class PendingCatalogPersistRequest(
    val expectedRevision: Long,
    val full: Boolean,
    val delta: DownloadedSongCatalogDelta?
)

internal data class FastIndexPersistenceRequest(
    val snapshot: DownloadLibrarySnapshot,
    val rebuildToken: ManagedLibraryFastIndexRebuildToken
)
