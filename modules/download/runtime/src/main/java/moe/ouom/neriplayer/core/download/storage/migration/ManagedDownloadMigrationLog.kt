package moe.ouom.neriplayer.core.download.storage.migration

import androidx.work.ListenableWorker
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.storage.directory.ManagedDownloadDirectoryIdentity
import moe.ouom.neriplayer.core.download.MigrationResult
import moe.ouom.neriplayer.core.download.execution.worker.stopReasonForLog
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedDownloadMigrationException
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationRequest

private const val TAG = "ManagedDownloadMigrationWorker"

internal fun logMigrationStarted(request: ManagedMigrationRequest, attempt: Int) {
    NPLogger.i(
        TAG,
        "下载目录迁移开始: workId=${request.workId}, attempt=$attempt, " +
            "from=${describeDirectory(request.fromDirectoryUri)}, to=${describeDirectory(request.toDirectoryUri)}, " +
            "minimumSource=${request.minimumSourceEntryCount}, checkpoint=${request.checkpointWorkId}"
    )
}

internal fun logMigrationResult(workId: String, result: MigrationResult) {
    val message = "下载目录迁移处理结束: workId=$workId, moved=${result.movedFiles}, skipped=${result.skippedFiles}, " +
        "cleanupFailed=${result.cleanupFailedFiles}, cleanupRetryable=${result.cleanupRetryableFailedFiles}, " +
        "retainedSources=${result.retainedSourceFiles}, " +
        "canSwitch=${result.canSwitchDirectory}"
    if (result.canReleasePreviousPermission) NPLogger.i(TAG, message) else NPLogger.w(TAG, message)
}

internal fun logMigrationFailure(workId: String, error: Throwable, attempt: Int, willRetry: Boolean) {
    val retryable = (error as? ManagedDownloadMigrationException)?.retryable
    NPLogger.w(
        TAG,
        "下载目录迁移失败: workId=$workId, attempt=$attempt, willRetry=$willRetry, markedRetryable=$retryable",
        error
    )
}

internal fun ListenableWorker.logMigrationStopped(attempt: Int) {
    NPLogger.w(TAG, "下载目录迁移被系统停止: workId=$id, attempt=$attempt, stopReason=${stopReasonForLog()}")
}

private fun describeDirectory(uri: String?): String =
    ManagedDownloadDirectoryIdentity.directoryIdentity(uri) ?: "default"
