package moe.ouom.neriplayer.core.download.manager.batch.request

import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.manager.runtime.settleAlreadyDownloadedOperation
import moe.ouom.neriplayer.data.model.SongItem

internal object GlobalDownloadManagerBatchRequestsPort : DownloadBatchRequestsPort {
    override suspend fun settleAlreadyDownloadedOperation(
        context: Context,
        song: SongItem,
        operationId: String?,
        expectedAttemptId: Long?,
        reason: String
    ): Boolean = GlobalDownloadManager.settleAlreadyDownloadedOperation(context, song, operationId, expectedAttemptId, reason)
}
