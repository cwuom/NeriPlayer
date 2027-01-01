package moe.ouom.neriplayer.core.download.index

import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.stableKey

import moe.ouom.neriplayer.data.model.download.DownloadedAudioEmbeddingState
import moe.ouom.neriplayer.core.download.storage.METADATA_SUFFIX
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.core.download.StoredEntry

internal object ManagedLibraryFastIndexEntryFactory {
    fun fromCompletedDownload(
        libraryId: String,
        song: SongItem,
        audio: StoredEntry,
        state: String,
        coverPath: String? = null,
        metadataEmbeddingState: DownloadedAudioEmbeddingState? = null,
        updatedAtMs: Long = System.currentTimeMillis()
    ): ManagedLibraryIndexEntry {
        val identity = song.identity()
        val stableKey = identity.stableKey()
        return ManagedLibraryIndexEntry(
            stableKey = stableKey,
            artifactId = "managed:$libraryId:$stableKey",
            audioName = audio.logicalName,
            audioReference = audio.reference,
            metadataName = "${audio.logicalName}$METADATA_SUFFIX",
            state = state,
            metadataEmbeddingState = metadataEmbeddingState,
            downloadTimeMs = audio.lastModifiedMs.takeIf { it > 0L },
            updatedAtMs = updatedAtMs,
            songId = song.id.takeIf { it > 0L },
            title = song.name,
            subtitle = song.subtitle,
            artist = song.artist,
            album = song.album,
            mediaUri = identity.mediaUri ?: song.mediaUri,
            channelId = song.channelId,
            audioId = song.audioId,
            subAudioId = song.subAudioId,
            youtubeContentLabel = song.youtubeContentLabel,
            playlistContextId = song.playlistContextId,
            durationMs = song.durationMs.takeIf { it > 0L },
            coverPath = coverPath,
            logicalCreatedAtMs = song.logicalCreatedAtMs
                ?: song.addedAt.takeIf { it > 0L }
                ?: audio.lastModifiedMs.takeIf { it > 0L },
            createdAtSource = song.createdAtSource
                ?: when {
                    song.logicalCreatedAtMs != null -> "MANAGED_COMMIT"
                    song.addedAt > 0L -> "DOWNLOAD_TIME"
                    audio.lastModifiedMs > 0L -> "MTIME"
                    else -> null
                },
            createdAtConfidence = song.createdAtConfidence
                ?: when {
                    song.logicalCreatedAtMs != null -> "EXACT"
                    song.addedAt > 0L || audio.lastModifiedMs > 0L -> "INFERRED"
                    else -> null
                }
        )
    }
}
