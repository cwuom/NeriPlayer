package moe.ouom.neriplayer.core.download.manager.commit

import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.model.download.DownloadFailureReason
import moe.ouom.neriplayer.data.model.download.DownloadStatus

internal object GlobalDownloadManagerFinalizedPublicationPort : DownloadFinalizedPublicationPort {
    override fun updateTaskStatus(
        songKey: String,
        status: DownloadStatus,
        expectedAttemptId: Long?,
        settleBatchPresentation: Boolean,
        operationId: String?,
        failureReason: DownloadFailureReason?
    ) =
        GlobalDownloadManager.updateTaskStatus(
            songKey,
            status,
            expectedAttemptId,
            settleBatchPresentation,
            operationId,
            failureReason
        )
}
