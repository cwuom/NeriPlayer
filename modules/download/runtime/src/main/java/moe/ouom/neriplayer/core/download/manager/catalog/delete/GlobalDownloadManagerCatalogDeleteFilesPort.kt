package moe.ouom.neriplayer.core.download.manager.catalog.delete

import kotlinx.coroutines.Job
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.manager.batch.requestDownloadTaskCancellation

internal object GlobalDownloadManagerCatalogDeleteFilesPort : DownloadCatalogDeleteFilesPort {
    override fun requestDownloadTaskCancellation(songKeys: Collection<String>): Job? =
        GlobalDownloadManager.requestDownloadTaskCancellation(songKeys)
}
