package moe.ouom.neriplayer.core.download.manager.facade

import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchPresentation
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadProgressController
import moe.ouom.neriplayer.core.download.manager.state.DownloadBatchPresentationRegistry
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.progress.forPublication
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.BatchDownloadTerminalState
import moe.ouom.neriplayer.data.model.download.DownloadFailureReason
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.stableKey

internal class DownloadTaskPresentationUpdates(
    private val batchPresentation: DownloadBatchPresentation,
    private val batchPresentations: DownloadBatchPresentationRegistry,
    private val progressController: DownloadProgressController,
    private val taskStore: DownloadTaskStore
) {
    internal fun updateTaskStatusImpl(
        songKey: String,
        status: DownloadStatus,
        expectedAttemptId: Long? = null,
        settleBatchPresentation: Boolean = true,
        operationId: String? = null,
        failureReason: DownloadFailureReason? = null,
        failureMessage: String? = null
    ) {
        val updated = taskStore.updateTaskStatus(
            songKey = songKey,
            status = status,
            expectedAttemptId = expectedAttemptId,
            failureReason = failureReason,
            failureMessage = failureMessage
        )
        if ((!updated && operationId.isNullOrBlank()) || !settleBatchPresentation) {
            return
        }
        val terminalOperationId = operationId?.takeIf(String::isNotBlank)
            ?: batchOperationIdForAttempt(songKey, expectedAttemptId)
        when (status) {
            DownloadStatus.COMPLETED -> batchPresentation.markBatchDownloadPresentationTerminal(
                songKey = songKey,
                attemptId = expectedAttemptId,
                terminalState = BatchDownloadTerminalState.COMPLETED,
                operationId = terminalOperationId
            )

            DownloadStatus.FAILED -> batchPresentation.markBatchDownloadPresentationTerminal(
                songKey = songKey,
                attemptId = expectedAttemptId,
                terminalState = BatchDownloadTerminalState.FAILED,
                operationId = terminalOperationId
            )

            DownloadStatus.CANCELLED -> batchPresentation.markBatchDownloadPresentationTerminal(
                songKey = songKey,
                attemptId = expectedAttemptId,
                terminalState = BatchDownloadTerminalState.CANCELLED,
                operationId = terminalOperationId
            )

            DownloadStatus.QUEUED,
            DownloadStatus.DOWNLOADING,
            DownloadStatus.WAITING_NETWORK -> Unit
        }
    }

    internal fun batchOperationIdForAttempt(
        songKey: String,
        attemptId: Long?
    ): String? {
        if (attemptId == null || attemptId <= 0L) return null
        val candidates = batchPresentations.presentations.value.values
            .mapNotNull { presentation ->
                if (presentation.memberAttemptIds[songKey] != attemptId) return@mapNotNull null
                presentation.memberOperationIds[songKey]
                    ?.takeIf(String::isNotBlank)
            }
            .distinct()
        return candidates.singleOrNull()
    }

    internal fun publishDownloadStage(
        song: SongItem,
        stage: DownloadStage,
        operationId: String? = null,
        attemptId: Long? = null,
        bytesRead: Long = 0L,
        totalBytes: Long = 0L
    ) {
        // 宿主入队尚未进入 AudioDownloadManager 的 operation 生命周期。队列阶段
        // 必须由已持有 durable task 身份的全局投影发布，不能被音频引用租约误判为旧回调
        progressController.updateDownloadProgress(
            DownloadProgress(
                songKey = song.stableKey(),
                songId = song.id,
                fileName = ManagedDownloadStorage.buildDisplayBaseName(song),
                bytesRead = bytesRead.coerceAtLeast(0L),
                totalBytes = totalBytes.coerceAtLeast(0L),
                speedBytesPerSec = 0L,
                stage = stage,
                attemptId = attemptId,
                operationId = operationId
            ).forPublication()
        )
    }
}
