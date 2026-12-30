package moe.ouom.neriplayer.core.download.manager.commit

import java.io.File
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.pendingAudioWriteNames
import moe.ouom.neriplayer.core.download.storage.METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.ManagedDownloadStorageJsonCodec
import moe.ouom.neriplayer.core.download.storage.PENDING_METADATA_SUFFIX
import moe.ouom.neriplayer.core.download.storage.backend.PieDocumentsProvider
import moe.ouom.neriplayer.core.download.storage.operation.content.toStoredEntry
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedAudioEmbeddingState
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata

internal class PendingCoreAudio(
    folder: File,
    song: SongItem,
    operationId: String,
    finalized: Boolean = false
) {
    val target = File(folder, "track.mp3")
    val receipt = File(folder, target.name + METADATA_SUFFIX)
    val pending = File(folder, pendingAudioWriteNames.buildPendingAudioWriteName(target.name))
    val pendingReceipt = File(folder, target.name + PENDING_METADATA_SUFFIX)
    val metadata = DownloadedAudioMetadata(
        stableKey = song.stableKey(), songId = song.id, name = song.name, album = song.album,
        operationId = operationId, audioFileName = target.name, downloadFinalized = finalized,
        artifactState = if (finalized) "FINALIZED" else "CORE_COMMITTED",
        metadataEmbeddingState = if (finalized) DownloadedAudioEmbeddingState.USER_DISABLED else null
    )

    init {
        pending.writeText("complete audio")
        val file = if (finalized) receipt else pendingReceipt
        file.writeText(ManagedDownloadStorageJsonCodec.downloadedAudioMetadataToJson(metadata).toString())
    }

    fun entry(card: PieDocumentsProvider? = null): StoredEntry {
        val audio = pending.toStoredEntry()
        if (card == null) return audio
        val uri = card.document(pending.name).toString()
        return audio.copy(reference = uri, mediaUri = uri, localFilePath = null)
    }
}
