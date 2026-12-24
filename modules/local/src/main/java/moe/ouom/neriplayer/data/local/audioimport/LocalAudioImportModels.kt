package moe.ouom.neriplayer.data.local.audioimport

import android.database.Cursor
import android.net.Uri
import java.io.Closeable
import java.io.File
import moe.ouom.neriplayer.data.local.media.LocalKnownSidecarReferences
import moe.ouom.neriplayer.data.model.SongItem

internal const val LOCAL_AUDIO_IMPORT_TAG = "LocalAudioImport"

data class QuickImportedSongSeed(
    val sourceRef: String,
    val displayName: String,
    val title: String?,
    val artist: String?,
    val album: String?,
    val durationMs: Long?,
    val sourceAddedAt: Long? = null,
    val sourceAddedAtSource: String? = null,
    val sourceAddedAtConfidence: String? = null,
    val sourceModifiedAtMs: Long? = null,
    val localFile: File? = null,
    val nearbyCoverUri: String? = null,
    val mediaStoreCoverUri: String? = null,
    val stableIdentitySource: String? = null,
    val sourceStableKey: String? = null,
    val matchedLyric: String? = null,
    val matchedTranslatedLyric: String? = null,
    val originalLyric: String? = null,
    val originalTranslatedLyric: String? = null,
    val matchedRomanizedLyric: String? = null,
    val originalRomanizedLyric: String? = null
)

internal data class QuickImportedAudioInfo(
    val displayName: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long? = null,
    val sourceAddedAt: Long? = null,
    val sourceAddedAtSource: String? = null,
    val sourceAddedAtConfidence: String? = null,
    val mediaStoreCoverUri: String? = null,
    val sourceModifiedAtMs: Long? = null
)

internal data class ExternalAudioCopyInfo(
    val displayName: String?,
    val sizeBytes: Long?,
    val sourceAddedAt: Long? = null,
    val sourceAddedAtSource: String? = null,
    val sourceAddedAtConfidence: String? = null,
    val sourceLastModifiedAt: Long? = null
)

internal data class ExternalProviderTimestampInfo(
    val dateAddedMs: Long? = null,
    val dateModifiedMs: Long? = null,
    val documentLastModifiedMs: Long? = null
)

internal data class ExternalAudioBaseInfo(
    val displayName: String?,
    val sizeBytes: Long?
)

internal data class StabilizedExternalAudio(
    val uri: Uri,
    val sourceAddedAt: Long? = null,
    val sourceAddedAtSource: String? = null,
    val sourceAddedAtConfidence: String? = null,
    val sourceModifiedAtMs: Long? = null
)

internal data class FolderScanCandidate(
    val uri: Uri,
    val displayName: String? = null,
    val nearbyCoverUri: String? = null,
    val sourceAddedAt: Long? = null,
    val sourceAddedAtSource: String? = null,
    val sourceAddedAtConfidence: String? = null,
    val durationMs: Long? = null,
    val knownSidecarReferences: LocalKnownSidecarReferences? = null
)

internal data class FolderTraversalResult(
    val candidates: List<FolderScanCandidate>,
    val visitedDirectoryCount: Int,
    val failedCount: Int,
    val mode: String
)

internal data class CompletedScanSongs(
    val songs: List<SongItem>,
    val metadataDeferred: Boolean
)

internal data class MediaStoreQueryResult(
    val cursor: Cursor,
    val totalCount: Int
) : Closeable {
    override fun close() {
        cursor.close()
    }
}

internal data class ExternalStorageFolderMediaStoreScope(
    val volumeName: String,
    val relativePath: String
)

data class QueriedFolderChild(
    val documentUri: Uri,
    val displayName: String,
    val mimeType: String,
    val isDirectory: Boolean,
    val lastModifiedMs: Long? = null,
    val durationMs: Long? = null
)
