package moe.ouom.neriplayer.core.download.execution.host

import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.core.download.execution.persistence.INTERRUPTED_DOWNLOAD_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.data.model.download.DownloadExecutionResult
import moe.ouom.neriplayer.data.model.download.execution.METADATA_ACTION_REQUIRED_OPERATION_STATE

internal fun shouldHandleHostStop(operationState: String?): Boolean {
    return operationState in setOf("PENDING_QUEUE", "QUEUED", "RETRYABLE", "STOPPED") ||
        operationState in INTERRUPTED_DOWNLOAD_OPERATION_STATES
}

internal fun resolveExecutionCancellationResult(
    operationState: String?
): DownloadExecutionResult? {
    return if (operationState == WAITING_STORAGE_MUTATION_OPERATION_STATE) {
        // 空间不足或目录迁移使用 CancellationException 退出传输，但它不是用户取消
        // 不能让共享泵把同批仍可运行的 operation 一起取消
        DownloadExecutionResult.AlreadyHandled
    } else {
        null
    }
}

internal fun requiresPumpRetry(result: DownloadExecutionResult): Boolean {
    return result == DownloadExecutionResult.Retry || result is DownloadExecutionResult.Failed
}

/** 宿主被系统回收后重新排入同一个持久 operation */
internal fun canScheduleDownloadOperation(currentState: String?): Boolean {
    return currentState == null ||
        currentState in setOf("PENDING_QUEUE", "QUEUED", "RETRYABLE") ||
        currentState in INTERRUPTED_DOWNLOAD_OPERATION_STATES
}

/** core 音频已持久提交后只占用资产收尾并发，不再挤占传输宿主窗口 */
internal fun requiresTransferHostAdmission(currentState: String?): Boolean {
    return currentState !in setOf(
        "CORE_COMMITTED",
        "ASSETS_ENRICHING",
        "DEGRADED_COMPLETE"
    )
}

internal fun shouldBlockExistingDownloadOperation(
    existingOperationId: String?,
    requestedOperationId: String,
    existingState: String?,
    existingReadable: Boolean,
    cancellationRequested: Boolean
): Boolean {
    return existingOperationId != null &&
        existingOperationId != requestedOperationId &&
        existingState in setOf(
            "PENDING_QUEUE",
            "QUEUED",
            "RETRYABLE",
            "RUNNING",
            "COMMITTING",
            "CORE_COMMITTED",
            "ASSETS_ENRICHING",
            "DEGRADED_COMPLETE",
            WAITING_STORAGE_MUTATION_OPERATION_STATE
        ) &&
        existingReadable &&
        !cancellationRequested
}

internal fun shouldBlockHostReschedule(
    preventReschedule: Boolean,
    alreadyStoppedByUser: Boolean
): Boolean = preventReschedule || alreadyStoppedByUser

internal fun resolveConcurrentExecutionResult(
    systemRetryStopPending: Boolean
): DownloadExecutionResult {
    return if (systemRetryStopPending) {
        DownloadExecutionResult.Retry
    } else {
        DownloadExecutionResult.AlreadyHandled
    }
}

internal fun resolvePreExecutionResult(
    currentState: String?
): DownloadExecutionResult? {
    return when (currentState) {
        null,
        "INVALID" -> DownloadExecutionResult.MissingOperation

        "CANCEL_REQUESTED",
        "CANCELLED" -> DownloadExecutionResult.Cancelled

        METADATA_ACTION_REQUIRED_OPERATION_STATE ->
            DownloadExecutionResult.UserActionRequired

        WAITING_STORAGE_MUTATION_OPERATION_STATE,
        "FINALIZED",
        "COMPLETED" -> DownloadExecutionResult.AlreadyHandled

        else -> null
    }
}

/** 争抢失败时保留仍可调度的 operation，等待赢家收尾后再次接管 */
internal fun resolveClaimFailureResult(
    currentState: String?,
    userStopped: Boolean
): DownloadExecutionResult {
    if (userStopped || currentState == "STOPPED") {
        return DownloadExecutionResult.UserStopped
    }
    resolvePreExecutionResult(currentState)?.let { return it }
    return when (currentState) {
        "PENDING_QUEUE",
        "QUEUED",
        "RETRYABLE" -> DownloadExecutionResult.Retry

        else -> DownloadExecutionResult.AlreadyHandled
    }
}
