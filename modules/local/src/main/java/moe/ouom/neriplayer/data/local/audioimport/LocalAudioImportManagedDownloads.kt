package moe.ouom.neriplayer.data.local.audioimport

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import java.io.File
import java.util.Locale
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.data.local.media.LocalKnownSidecarReferences
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.NearbyLyricReferences
import moe.ouom.neriplayer.data.local.media.isMediaStoreSidecarReference
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.data.model.local.LocalAudioScanPhase

internal const val LEGACY_DOWNLOAD_ROOT = "/storage/emulated/0/neriplayer-download"

internal fun buildKnownManagedSidecarReferences(
    context: Context,
    songs: List<SongItem>
): Map<String, LocalKnownSidecarReferences> {
    val snapshot = runCatching {
        LocalMediaHostAccess.downloads.cachedDownloadLibrarySnapshot(context)
    }.getOrNull() ?: return emptyMap()
    val metadataByName = snapshot.metadataEntriesByAudioName.entries.associateBy(
        keySelector = { it.key.lowercase(Locale.ROOT) },
        valueTransform = { it.value }
    )
    val metadataValuesByName = snapshot.metadataByAudioName.entries.associateBy(
        keySelector = { it.key.lowercase(Locale.ROOT) },
        valueTransform = { it.value }
    )
    return songs.mapNotNull { song ->
        val localPath = song.localFilePath
            ?.takeIf { path ->
                path == LEGACY_DOWNLOAD_ROOT ||
                    path.startsWith(LEGACY_DOWNLOAD_ROOT + File.separator)
            }
            ?: return@mapNotNull null
        val displayName = song.localFileName
            ?.takeIf(String::isNotBlank)
            ?: File(localPath).name
        val normalizedName = displayName.lowercase(Locale.ROOT)
        val metadataReference = metadataByName[normalizedName]
            ?.reference
            ?.takeIf(String::isNotBlank)
            ?.takeUnless(::isMediaStoreSidecarReference)
        val coverReference = metadataValuesByName[normalizedName]
            ?.coverPath
            ?.takeIf(snapshot.knownReferences::contains)
        if (metadataReference == null && coverReference == null) {
            return@mapNotNull null
        }
        val source = song.mediaUri?.takeIf(String::isNotBlank)
            ?: return@mapNotNull null
        source to LocalKnownSidecarReferences(
            lyrics = NearbyLyricReferences(
            original = null,
            translated = null,
            romanized = null
            ),
            metadata = metadataReference,
            cover = coverReference
        )
    }.toMap()
}

internal fun configuredManagedDownloadTreeDocumentId(): String? {
    val configuredUri = LocalMediaHostAccess.downloads.configuredDirectoryUri() ?: return null
    if (configuredUri.isBlank()) return null
    return runCatching {
        DocumentsContract.getTreeDocumentId(configuredUri.toUri())
    }.getOrNull()
}

internal suspend fun loadManagedDownloadSnapshotForScan(
    context: Context,
    progress: LocalAudioScanProgressEmitter? = null,
    forceRefresh: Boolean = false
): DownloadLibrarySnapshot? {
    val cachedSnapshot = if (forceRefresh) null else runCatching {
        readDownloadIndexStage(progress) {
            LocalMediaHostAccess.downloads.cachedDownloadLibrarySnapshot(context)
        }
    }.logFallback(LOCAL_AUDIO_IMPORT_TAG) { "cached download index unavailable for local scan, rebuilding" }.getOrNull()
    if (cachedSnapshot?.isCompleteForScan() == true) {
        return cachedSnapshot
    }
    return runCatching {
        readDownloadIndexStage(progress) {
            LocalMediaHostAccess.downloads.buildDownloadLibrarySnapshot(
                context = context,
                forceRefresh = true
            )
        }
    }.getOrRethrowCancellation { error ->
        NPLogger.w(LOCAL_AUDIO_IMPORT_TAG, "managed download snapshot unavailable for local scan", error)
    }
}

private fun DownloadLibrarySnapshot.isCompleteForScan(): Boolean {
    return rootEntriesComplete && sidecarEntriesComplete
}

private suspend fun <T> readDownloadIndexStage(
    progress: LocalAudioScanProgressEmitter?,
    block: suspend () -> T
): T {
    if (progress == null) return block()
    return awaitScanStage(progress = progress, phase = LocalAudioScanPhase.READING_DOWNLOAD_INDEX, block = block)
}

internal fun isManagedExternalAudioCandidate(
    context: Context,
    uri: Uri,
    sourceFile: File?
): Boolean {
    val probe = managedExternalAudioProbe(uri, sourceFile)
    return runCatching {
        LocalMediaHostAccess.downloads.isLikelyManagedDownloadSong(context, probe)
    }.getOrRethrowCancellation { error ->
        NPLogger.d(LOCAL_AUDIO_IMPORT_TAG, "managed external audio check unavailable for $uri: ${error.message}")
    } == true
}

private fun managedExternalAudioProbe(uri: Uri, sourceFile: File?): SongItem {
    return SongItem(
        id = 0L,
        name = sourceFile?.name ?: uri.lastPathSegment ?: uri.toString(),
        artist = "",
        album = LocalSongSupport.LOCAL_ALBUM_IDENTITY,
        albumId = 0L,
        durationMs = 0L,
        coverUrl = null,
        mediaUri = uri.toString(),
        localFileName = sourceFile?.name,
        localFilePath = sourceFile?.absolutePath,
        channelId = "local"
    )
}
