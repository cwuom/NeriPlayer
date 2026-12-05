package moe.ouom.neriplayer.core.download.manager.batch

import android.content.Context
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadClearOwnershipCapture
import moe.ouom.neriplayer.core.download.DownloadClearSettlement
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.execution.clear.DownloadClearFenceReleaseResult
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.CancellationSnapshot
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.manager.state.DownloadClearState
import moe.ouom.neriplayer.core.download.policy.clear.DOWNLOAD_CLEAR_MAX_DURABLE_RETRY_ROUNDS
import moe.ouom.neriplayer.core.download.policy.clear.DownloadClearRoomTimeoutException
import moe.ouom.neriplayer.core.download.policy.clear.shouldDeferDownloadClearAfterDurableRetry
import moe.ouom.neriplayer.core.download.policy.clear.withDownloadClearRoomTimeout
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore

internal const val DOWNLOAD_CANCEL_JOURNAL_RETRY_DELAY_MS = 150L

internal const val DOWNLOAD_CANCEL_JOURNAL_MAX_ATTEMPTS = 3

internal const val DOWNLOAD_CANCEL_DURABLE_RETRY_DELAY_MS = 1_000L

internal const val DOWNLOAD_CLEAR_FENCE_WAIT_POLL_MS = 100L

internal const val DOWNLOAD_CLEAR_FENCE_WAIT_TIMEOUT_MS = 2_000L

internal suspend fun captureDownloadClearOwnership(
    context: Context,
    clearStartedAtMs: Long
): DownloadClearOwnershipCapture {
    val operationIdentities = DownloadExecutionRoomStore
        .listCancellationIdentitiesAnyLibrary(context)
        .filter { identity ->
            clearStartedAtMs <= 0L || identity.createdAtMs <= clearStartedAtMs
        }
    // 旧版本可能只留下私有 staging 恢复清单而没有 Room operation
    // 持久准入栅栏已经生效，此时枚举到的工作文件都属于本次清空前的任务
    val pendingWorkingDownloads = ManagedDownloadStorage
        .listPendingResumableDownloads(context)
    return DownloadClearOwnershipCapture(
        operationIdentities = operationIdentities,
        pendingWorkingDownloads = pendingWorkingDownloads
    )
}

internal suspend fun awaitDownloadClearFenceRelease(context: Context): Boolean {
    val released = withTimeoutOrNull(DOWNLOAD_CLEAR_FENCE_WAIT_TIMEOUT_MS.milliseconds) {
        while (PersistentDownloadClearFenceStore.hasPersistedFence(context)) {
            delay(DOWNLOAD_CLEAR_FENCE_WAIT_POLL_MS.milliseconds)
        }
        true
    } == true
    if (!released) {
        NPLogger.w(
            TAG,
            "等待下载清空 fence 超时，保留持久恢复而不继续阻塞调用方: " +
                "timeoutMs=$DOWNLOAD_CLEAR_FENCE_WAIT_TIMEOUT_MS"
        )
    }
    return released
}

internal class DownloadClearFence(
    private val clearCoordinator: DownloadClearCoordinator,
    private val downloadAdmissionGate: DownloadAdmissionGate,
    private val downloadClear: DownloadClearState<DownloadClearSettlement>,
    private val taskStore: DownloadTaskStore
) {
    internal fun finishReleasedTaskClearState(context: Context): Boolean {
        // delete intent 属于下载文件/catalog 删除事务，不属于任务清空横幅。
        // task fence 一旦释放，4/4 就必须结束，否则全选删除会一直显示“整理记录中”。
        if (PersistentDownloadClearFenceStore.isTaskProgressActive(context)) {
            return false
        }
        val openGeneration = downloadAdmissionGate.openTicketOrNull() ?: return false
        downloadClear.visibility.finishGeneration(openGeneration)
        taskStore.currentClearPresentationToken()?.let { token ->
            taskStore.finishClearPresentation(token) {
                !PersistentDownloadClearFenceStore.isTaskProgressActive(context) &&
                    downloadAdmissionGate.openTicketOrNull() == openGeneration
            }
        }
        return true
    }

    internal suspend fun activateDownloadClearFence(context: Context): Boolean {
        for (retryRound in 1..DOWNLOAD_CLEAR_MAX_DURABLE_RETRY_ROUNDS) {
            if (PersistentDownloadClearFenceStore.activate(context)) {
                return true
            }
            NPLogger.w(
                TAG,
                "下载清空栅栏落盘失败，保持清空状态并重试: retryRound=$retryRound"
            )
            if (shouldDeferDownloadClearAfterDurableRetry(retryRound)) {
                break
            }
            clearCoordinator.stopDownloadExecutionImmediately(
                context = context,
                reason = "waiting for durable download clear fence"
            )
            delay(DOWNLOAD_CANCEL_DURABLE_RETRY_DELAY_MS.milliseconds)
        }
        NPLogger.e(
            TAG,
            "下载清空栅栏持久化达到有界重试上限，保留内存栅栏: " +
                "maxRounds=$DOWNLOAD_CLEAR_MAX_DURABLE_RETRY_ROUNDS"
        )
        return false
    }

    internal suspend fun clearDownloadClearFence(
        context: Context,
        expectedEpoch: Long
    ): Boolean {
        for (retryRound in 1..DOWNLOAD_CLEAR_MAX_DURABLE_RETRY_ROUNDS) {
            when (
                PersistentDownloadClearFenceStore.clearIfCurrent(
                    context = context,
                    expectedEpoch = expectedEpoch
                )
            ) {
                DownloadClearFenceReleaseResult.RELEASED,
                DownloadClearFenceReleaseResult.SUPERSEDED -> return true

                DownloadClearFenceReleaseResult.FAILED -> {
                    NPLogger.w(
                        TAG,
                        "下载清空栅栏移除失败，继续阻止新下载并重试: retryRound=$retryRound"
                    )
                    if (shouldDeferDownloadClearAfterDurableRetry(retryRound)) {
                        break
                    }
                    clearCoordinator.stopDownloadExecutionImmediately(
                        context = context,
                        reason = "download clear fence still active"
                    )
                    delay(DOWNLOAD_CANCEL_DURABLE_RETRY_DELAY_MS.milliseconds)
                }
            }
        }
        NPLogger.e(
            TAG,
            "下载清空栅栏释放达到有界重试上限，保留持久栅栏: " +
                "maxRounds=$DOWNLOAD_CLEAR_MAX_DURABLE_RETRY_ROUNDS"
        )
        return false
    }

    internal suspend fun requestAllDownloadOperationCancellation(
        context: Context,
        operationIds: Collection<String>? = null
    ): CancellationSnapshot {
        for (retryRound in 1..DOWNLOAD_CLEAR_MAX_DURABLE_RETRY_ROUNDS) {
            repeat(DOWNLOAD_CANCEL_JOURNAL_MAX_ATTEMPTS) { attempt ->
                try {
                    return withDownloadClearRoomTimeout(
                        operation = "request clear cancellations"
                    ) {
                        if (operationIds == null) {
                            DownloadExecutionRoomStore.requestCancelAll(context)
                        } else {
                            DownloadExecutionRoomStore.requestCancelOperations(
                                context = context,
                                operationIds = operationIds
                            )
                        }
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (timeout: DownloadClearRoomTimeoutException) {
                    NPLogger.w(
                        TAG,
                        "清空 Room 查询超时，保留 durable fence 并交由恢复重试: " +
                            timeout.message
                    )
                    throw timeout
                } catch (error: Throwable) {
                    NPLogger.w(
                        TAG,
                        "批量标记持久下载取消失败: attempt=${attempt + 1}/" +
                            "$DOWNLOAD_CANCEL_JOURNAL_MAX_ATTEMPTS, error=${error.message}",
                        error
                    )
                    if (attempt + 1 < DOWNLOAD_CANCEL_JOURNAL_MAX_ATTEMPTS) {
                        delay((DOWNLOAD_CANCEL_JOURNAL_RETRY_DELAY_MS * (attempt + 1)).milliseconds)
                    }
                }
            }
            if (shouldDeferDownloadClearAfterDurableRetry(retryRound)) {
                break
            }
            NPLogger.w(
                TAG,
                "批量取消等待持久化存储恢复: retryRound=$retryRound"
            )
            clearCoordinator.stopDownloadExecutionImmediately(
                context = context,
                reason = "waiting for durable download cancellation",
                operationIds = operationIds
            )
            delay(DOWNLOAD_CANCEL_DURABLE_RETRY_DELAY_MS.milliseconds)
        }
        throw IllegalStateException(
            "批量取消持久化在有界重试后仍不可用: " +
                "maxRounds=$DOWNLOAD_CLEAR_MAX_DURABLE_RETRY_ROUNDS"
        )
    }
}
