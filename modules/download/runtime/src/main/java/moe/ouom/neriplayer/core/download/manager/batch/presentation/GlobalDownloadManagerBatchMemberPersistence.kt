package moe.ouom.neriplayer.core.download.manager.batch.presentation

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchIdentity
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.manager.state.DownloadBatchPresentationRegistry
import moe.ouom.neriplayer.core.download.presentation.downloadProgressFraction
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberTerminal
import moe.ouom.neriplayer.data.model.download.BatchDownloadTerminalState
import moe.ouom.neriplayer.data.model.download.DownloadProgress

internal class DownloadBatchMemberPersistence(
    private val scope: CoroutineScope,
    private val batchPresentations: DownloadBatchPresentationRegistry
) {
    fun persistInitialBatchMemberCompletion(
        context: Context,
        presentationId: Long,
        stableKeys: Collection<String>
    ) {
        val identity = batchPresentations.durableIdentity(presentationId) ?: return
        val keys = stableKeys.map(String::trim).filter(String::isNotBlank).distinct()
        if (keys.isEmpty()) return
        scope.launch {
            runCatching {
                DownloadExecutionRoomStore.markInitialBatchMembersCompleted(
                    context = context.applicationContext,
                    identity = identity,
                    stableKeys = keys
                )
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "持久化批次初始完成成员失败，保留 Room 批次等待对账: " +
                        "batchId=${identity.batchId}, error=${error.message}",
                    error
                )
            }
        }
    }

    fun persistBatchMemberProgress(
        context: Context,
        progress: DownloadProgress
    ) {
        val operationId = progress.operationId?.takeIf(String::isNotBlank) ?: return
        val fractionMilli = (downloadProgressFraction(progress) * 1_000f).toInt()
            .coerceIn(0, 1_000)
        scope.launch {
            runCatching {
                DownloadExecutionRoomStore.updateBatchMembersForOperation(
                    context = context.applicationContext,
                    operationId = operationId,
                    stableKey = progress.songKey,
                    attemptId = progress.attemptId,
                    fractionMilli = fractionMilli
                )
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "持久化批次成员进度失败，保留 operation 检查点等待恢复: " +
                        "operationId=$operationId, error=${error.message}",
                    error
                )
            }
        }
    }

    fun persistBatchMemberTerminal(
        context: Context,
        songKey: String,
        attemptId: Long?,
        terminalState: BatchDownloadTerminalState,
        operationId: String? = null,
        capturedTargets: Map<DownloadBatchIdentity, String> = emptyMap(),
        observedFractionMilli: Int = 0
    ) {
        val terminalBits = when (terminalState) {
            BatchDownloadTerminalState.COMPLETED -> DownloadBatchMemberTerminal.COMPLETED
            BatchDownloadTerminalState.FAILED -> DownloadBatchMemberTerminal.FAILED
            BatchDownloadTerminalState.CANCELLED -> DownloadBatchMemberTerminal.CANCELLED
        }
        scope.launch {
            runCatching {
                val normalizedOperationId = operationId?.takeIf(String::isNotBlank)
                val identitiesByOperation = capturedTargets.toMutableMap()
                // 进程重连后 UI 投影可能尚未恢复，仍可从当前 operation 的持久身份恢复。
                // 不能再遍历异步执行时的 UI 状态，否则旧回调可能命中新批次
                if (identitiesByOperation.isEmpty()) {
                    normalizedOperationId?.let { boundOperationId ->
                        val request = DownloadExecutionRoomStore.read(
                            context = context.applicationContext,
                            operationId = boundOperationId
                        )
                        val batchId = request?.batchId
                        val batchGeneration = request?.batchGeneration
                        if (batchId != null && batchGeneration != null) {
                            identitiesByOperation.putIfAbsent(
                                DownloadBatchIdentity(
                                    batchId = batchId,
                                    generation = batchGeneration
                                ),
                                boundOperationId
                            )
                        }
                    }
                }
                if (identitiesByOperation.isEmpty()) {
                    NPLogger.d(
                        TAG,
                        "批次终态回调缺少匹配的 batch/operation 身份，拒绝按 stableKey 写入: " +
                            "songKey=$songKey, operationId=$normalizedOperationId, attemptId=$attemptId"
                    )
                } else {
                    identitiesByOperation.forEach { (identity, boundOperationId) ->
                        DownloadExecutionRoomStore.markBatchMemberTerminal(
                            context = context.applicationContext,
                            identity = identity,
                            stableKey = songKey,
                            operationId = boundOperationId,
                            attemptId = attemptId,
                            terminalBits = terminalBits,
                            fractionMilli = observedFractionMilli
                        )
                    }
                }
                normalizedOperationId?.let { boundOperationId ->
                    // UI 投影缺失或已被清理时，按 operation 直接回写 Room 批次成员，
                    // 让末尾终态不依赖内存里的 memberOperationIds
                    DownloadExecutionRoomStore.markBatchMembersForOperation(
                        context = context.applicationContext,
                        operationId = boundOperationId,
                        stableKey = songKey,
                        attemptId = attemptId,
                        terminalBits = terminalBits,
                        fractionMilli = observedFractionMilli
                    )
                }
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "持久化批次成员终态失败，保留 operation 状态等待恢复: " +
                        "songKey=$songKey, error=${error.message}",
                    error
                )
            }
        }
    }
}
