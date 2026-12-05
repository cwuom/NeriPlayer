package moe.ouom.neriplayer.core.download

data class StartupRecoveryResult(
    val cleanedCount: Int = 0,
    val failedCount: Int = 0,
    /** 权限或作用域恢复前立即重试没有意义，但持久记录仍必须保留 */
    val externalSignalRequiredCount: Int = 0,
    /** 已跨过核心提交边界的 pending，不属于清空失败或待重试项 */
    val protectedCount: Int = 0,
    /** 本轮已确认属于持久核心的引用，供清空快照复用，避免再次读取 SAF 元数据 */
    val protectedReferences: Set<String> = emptySet(),
    /** 仅返回实际删除失败所对应的歌曲，不能用所有输入 operation 代替 */
    val failedStableKeys: Set<String> = emptySet()
) {
    val hasRecoveredEntries: Boolean
        get() = cleanedCount > 0 || failedCount > 0
    val immediatelyRetryableFailedCount: Int
        get() = (failedCount - externalSignalRequiredCount).coerceAtLeast(0)
}

internal data class TemporaryDirectoryEntries(
    val entries: List<StoredEntry>,
    val isComplete: Boolean,
    val exists: Boolean
)

data class FinalizedPendingAudioPromotion(
    val audio: StoredEntry,
    val terminalTemporaryWriteCleanupRecorded: Boolean
)

internal data class PendingAudioWriteScanResult(
    val entries: List<StoredEntry>,
    val isComplete: Boolean
)

internal data class PendingArtifactScanResult(
    val count: Int,
    val isComplete: Boolean,
    /** 已确认属于核心音频的 pending 项，不应阻塞清空收敛 */
    val protectedCount: Int = 0,
    /** 迁移时会阻断复制的 pending 音频及其 metadata 配对 */
    val migrationBlockingArtifactCount: Int = count,
    /** 没有同名 pending 音频的 metadata 凭据，迁移会保留但不反复重试 */
    val migrationMetadataOnlyArtifactCount: Int = 0
) {
    val blockingCount: Int
        get() = (count - protectedCount.coerceAtLeast(0)).coerceAtLeast(0)
}
