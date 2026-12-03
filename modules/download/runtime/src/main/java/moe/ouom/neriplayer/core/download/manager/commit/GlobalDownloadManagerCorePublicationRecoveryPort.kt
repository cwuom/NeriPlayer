package moe.ouom.neriplayer.core.download.manager.commit

import android.content.Context
import moe.ouom.neriplayer.core.download.CoreRecoveryAudioCandidate
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.manager.recovery.resolveCoreRecoveryAudioCandidate
import moe.ouom.neriplayer.core.download.manager.runtime.publishDownloadStage
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadFailureReason
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus

internal object GlobalDownloadManagerCorePublicationRecoveryPort : DownloadCorePublicationRecoveryPort {
    override suspend fun resolveCoreRecoveryAudioCandidate(
        context: Context,
        song: SongItem,
        operationId: String?,
        allowFormalAudio: Boolean
    ): CoreRecoveryAudioCandidate? =
        GlobalDownloadManager.resolveCoreRecoveryAudioCandidate(
            context = context,
            song = song,
            operationId = operationId,
            allowFormalAudio = allowFormalAudio
        )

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
