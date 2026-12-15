package moe.ouom.neriplayer.core.download.execution.persistence

import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchEntity
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberEntity
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import moe.ouom.neriplayer.data.model.stableKey

internal data class StateEntry(
    val request: DownloadExecutionRequest,
    val queueOrder: Int,
    val createdAtMs: Long,
    val state: String = "",
    val updatedAtMs: Long = createdAtMs,
    val retryCount: Int = 0,
    val nextRetryAtMs: Long? = null,
    val lastErrorCode: String? = null
)

internal data class PostCoreRetryRecord(
    val retryCount: Int,
    val nextRetryAtMs: Long,
    val updatedAtMs: Long
)

internal data class OperationSnapshot(
    val request: DownloadExecutionRequest,
    val state: String
)

internal data class OperationRequestMetadata(
    val operationId: String,
    val stableKey: String,
    val state: String,
    val preserveStaging: Boolean,
    val requiresWifiNetwork: Boolean,
    val attemptId: Long?,
    val artifactLeaseId: String,
    val userInitiated: Boolean,
    val downloadAudioQuality: DownloadAudioQualitySelection?
)

internal data class CoreCommitJournalRecovery(
    val outcome: Outcome,
    val state: String?,
    val stopRequestedByUser: Boolean
) {
    internal enum class Outcome {
        COMMITTED,
        PREPARED,
        MISSING,
        BLOCKED
    }
}

internal data class CancellationSnapshot(
    val entries: List<StateEntry>,
    val operationIds: List<String>,
    val stableKeys: Set<String>,
    val requestedAtMs: Long
)

/** 取消入口固定的时间边界，避免替代 operation 被旧收敛误触碰 */
internal data class CancellationBoundary(
    val stableKey: String,
    val createdAtMsAtMost: Long
)

internal data class OperationIdentity(
    val operationId: String,
    val stableKey: String,
    val createdAtMs: Long = 0L
)

internal data class ProgressCheckpoint(
    val bytesWritten: Long,
    val totalBytes: Long?
)

internal data class ProgressEntry(
    val request: DownloadExecutionRequest,
    val state: String,
    val bytesWritten: Long,
    val totalBytes: Long?,
    val stopRequestedByUser: Boolean,
    val updatedAtMs: Long,
    val queueOrder: Int = 0,
    val nextRetryAtMs: Long? = null,
    val lastErrorCode: String? = null,
    val batchStateBits: Int? = null
)

internal data class DownloadBatchIdentity(
    val batchId: String,
    val generation: Long
)

internal data class DownloadBatchClearCapture(
    val identities: List<DownloadBatchIdentity>,
    val operationIdentities: List<OperationIdentity>,
    val stableKeys: Set<String>
)

internal data class DownloadBatchRecoverySnapshot(
    val batch: DownloadBatchEntity,
    val members: List<DownloadBatchMemberEntity>,
    val isConsistent: Boolean = batch.totalCount == members.size &&
        members.map { member -> member.ordinal } == members.indices.toList() &&
        members.map { member -> member.stableKey }.distinct().size == members.size &&
        members.all { member -> member.batchId == batch.batchId }
)

internal data class DownloadBatchNetworkPolicy(
    val identity: DownloadBatchIdentity,
    val stateBits: Int,
    val networkGeneration: Long?
)

internal enum class BatchMemberMutation {
    APPLIED,
    IDEMPOTENT,
    STALE,
    MISSING
}

internal data class BatchMemberBinding(
    val stableKey: String,
    val operationId: String,
    val attemptId: Long?
)

/**
 * [payloadWasRead] 为 false 时载荷缺失或来自更新版本，调用方只能跳过该行，
 * 不能把它当作损坏载荷作废
 */
internal data class HeaderRequestRead(
    val request: DownloadExecutionRequest?,
    val payloadWasRead: Boolean
)
