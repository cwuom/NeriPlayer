package moe.ouom.neriplayer.core.download.execution.clear

import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator

/**
 * 直接换目录到此结束，不管换成没换成
 *
 * 先撤掉“正在换目录”的记录，再叫醒这期间排队的下载，顺序反过来它们会接着等
 */
suspend fun endDownloadDirectoryChange(context: Context, operationId: String) {
    ManagedLibraryProcessingCoordinator.complete(context, operationId)
    GlobalDownloadManager.recoverPendingDownloadsAfterStorageMutation(context)
}
