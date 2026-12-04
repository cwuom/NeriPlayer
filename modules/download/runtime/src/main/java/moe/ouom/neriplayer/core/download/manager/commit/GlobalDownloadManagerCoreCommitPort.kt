package moe.ouom.neriplayer.core.download.manager.commit

import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.manager.runtime.publishDownloadStage
import moe.ouom.neriplayer.core.player.download.DownloadedSidecarReferences
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadFailureReason
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus

internal object GlobalDownloadManagerCoreCommitPort : DownloadCoreCommitPort {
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

    override suspend fun rollbackCancelledDownload(
        context: Context,
        song: SongItem,
        storedAudio: StoredEntry?,
        sidecarReferences: DownloadedSidecarReferences?,
        operationId: String?
    ) =
        GlobalDownloadManager.rollbackCancelledDownload(context, song, storedAudio, sidecarReferences, operationId)

    override fun publishDownloadStage(
        song: SongItem,
        stage: DownloadStage,
        operationId: String?,
        attemptId: Long?,
        bytesRead: Long,
        totalBytes: Long
    ) =
        GlobalDownloadManager.publishDownloadStage(song, stage, operationId, attemptId, bytesRead, totalBytes)
}
