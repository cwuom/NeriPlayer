package moe.ouom.neriplayer.core.download.manager.catalog

import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.model.download.DownloadedSong

internal object GlobalDownloadManagerCatalogPublicationPort : DownloadCatalogPublicationPort {
    override suspend fun awaitAllDownloadedSongDeletions(): Boolean = GlobalDownloadManager.catalogDeletion.awaitAllDownloadedSongDeletions()

    override fun persistDownloadedSongsCatalog(context: Context, songs: List<DownloadedSong>): Boolean =
        GlobalDownloadManager.catalogScan.persistDownloadedSongsCatalog(context, songs)

    override fun scanLocalFiles(context: Context, forceRefresh: Boolean) = GlobalDownloadManager.scanLocalFiles(context, forceRefresh)
}
