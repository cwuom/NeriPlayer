package moe.ouom.neriplayer.core.download.manager.catalog.delete

import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.manager.runtime.publishDownloadStage
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadStage

internal object GlobalDownloadManagerDeleteWaitingTasksPort : DownloadDeleteWaitingTasksPort {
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
