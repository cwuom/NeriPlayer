package moe.ouom.neriplayer.core.download.manager.batch.presentation

import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchPresentationPort
import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogIndex
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceLookup
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedSong

internal object GlobalDownloadManagerBatchPresentationPort : DownloadBatchPresentationPort {
    override fun findFastCachedDownloadedSong(
        context: Context,
        song: SongItem,
        catalogIndex: DownloadedSongCatalogIndex,
        observeReference: (String) -> ManagedDownloadReferenceLookup.Observation?
    ): DownloadedSong? = GlobalDownloadManager.findFastCachedDownloadedSong(context, song, catalogIndex, observeReference)
}
