package moe.ouom.neriplayer.core.download.manager.catalog.metadata

import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.execution.clear.endDownloadDirectoryChange

internal object GlobalDownloadManagerCatalogScanPort : DownloadCatalogScanPort {
    override suspend fun awaitAllDownloadedSongDeletions(): Boolean =
        GlobalDownloadManager.catalogDeletion.awaitAllDownloadedSongDeletions()

    override fun isDownloadedSongDeletionActive(): Boolean =
        GlobalDownloadManager.catalogDeletion.isDownloadedSongDeletionActive()

    override suspend fun isFullLibraryDeleteCancellationSettled(context: Context): Boolean =
        GlobalDownloadManager.clearRecovery.isFullLibraryDeleteCancellationSettled(context)

    override fun schedulePostponedArtifactRecovery(context: Context, publishedRootKey: String?) =
        GlobalDownloadManager.admission.schedulePostponedArtifactRecovery(context, publishedRootKey)

    // 与门面既有同步入口使用同一把锁
    override fun <T> withCatalogRefreshMonitor(block: () -> T): T =
        synchronized(GlobalDownloadManager, block)

    override suspend fun endDirectoryChange(context: Context, operationId: String) =
        endDownloadDirectoryChange(context, operationId)
}
