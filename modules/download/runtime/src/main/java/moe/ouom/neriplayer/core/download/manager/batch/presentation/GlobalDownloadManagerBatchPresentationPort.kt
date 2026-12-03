package moe.ouom.neriplayer.core.download.manager.batch.presentation

import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchPresentationPort
import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogIndex
import moe.ouom.neriplayer.core.download.manager.runtime.findFastCachedDownloadedSong
import moe.ouom.neriplayer.core.download.manager.runtime.isMetadataOwnedBySong
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceLookup
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.DownloadedSong

internal object GlobalDownloadManagerBatchPresentationPort : DownloadBatchPresentationPort {
    override fun findFastCachedDownloadedSong(
        context: Context,
        song: SongItem,
        catalogIndex: DownloadedSongCatalogIndex,
        observeReference: (String) -> ManagedDownloadReferenceLookup.Observation?
    ): DownloadedSong? = GlobalDownloadManager.findFastCachedDownloadedSong(context, song, catalogIndex, observeReference)

    override fun matchesExpectedDownloadFileName(song: SongItem, audio: StoredEntry): Boolean =
        GlobalDownloadManager.matchesExpectedDownloadFileName(song, audio)

    override fun isMetadataOwnedBySong(metadata: DownloadedAudioMetadata, song: SongItem): Boolean =
        GlobalDownloadManager.isMetadataOwnedBySong(metadata, song)

    override fun clearBatchDownloadPresentation(batchId: Long) =
        GlobalDownloadManager.clearBatchDownloadPresentation(batchId)
}
