package moe.ouom.neriplayer.core.download.manager.batch

import android.content.Context
import kotlinx.coroutines.Job
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose

internal object GlobalDownloadManagerClearCoordinatorPort : DownloadClearCoordinatorPort {
    override fun clearBatchDownloadPresentation(batchId: Long?) =
        GlobalDownloadManager.clearBatchDownloadPresentation(batchId)

    override fun requestAllDownloadTaskCancellation(
        purpose: DownloadClearPurpose,
        forceConvergence: Boolean
    ): Job =
        GlobalDownloadManager.requestAllDownloadTaskCancellation(purpose, forceConvergence)

    override fun scheduleCancellationConvergence(
        context: Context,
        songKey: String,
        cancellationGeneration: Long?,
        operationIds: Set<String>
    ) =
        GlobalDownloadManager.scheduleCancellationConvergence(context, songKey, cancellationGeneration, operationIds)
}
