package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationCopyReceipt
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationEntry

data class MigrationResult(
    val movedFiles: Int,
    val skippedFiles: Int,
    val cleanupFailedFiles: Int = 0,
    val cleanupRetryableFailedFiles: Int = 0,
    /** 复制后被别的应用改过、按设计留在旧目录的源文件数；迁移本身已完成，不算跳过或失败 */
    val retainedSourceFiles: Int = 0
) {
    val canSwitchDirectory: Boolean
        get() = skippedFiles == 0
    val canReleasePreviousPermission: Boolean
        get() = canSwitchDirectory && cleanupFailedFiles == 0
    val hasOnlyRetryableCleanupFailures: Boolean
        get() = cleanupFailedFiles > 0 &&
            cleanupRetryableFailedFiles == cleanupFailedFiles
}

/**
 * 校验通过后在删源途中被杀、重启接着收尾时，CLEANING_UP 阶段内部的几个步骤。
 * 普通迁移的清理不设置步骤（null），行为和以前一样
 */
enum class MigrationCleanupStep {
    CHECKING_TARGETS,
    REPAIRING_METADATA,
    RECHECKING_TARGETS,
    /** 重建过缺失的目标后，删源前逐个核对旧文件夹里剩下的文件内容 */
    CHECKING_SOURCES,
    DELETING_SOURCES
}

enum class MigrationStage {
    PREPARING,
    COPYING,
    REWRITING_METADATA,
    VERIFYING,
    CLEANING_UP,
    FINALIZING
}

data class MigrationProgress(
    val stage: MigrationStage,
    val totalFiles: Int,
    val processedFiles: Int,
    val copiedFiles: Int,
    val copiedBytes: Long,
    val totalBytes: Long,
    val metadataFilesProcessed: Int,
    val metadataFilesTotal: Int,
    val cleanupFilesProcessed: Int,
    val cleanupFilesTotal: Int,
    val currentFileName: String? = null,
    val verificationFilesProcessed: Int = 0,
    val verificationFilesTotal: Int = 0,
    val verifiedBytes: Long = 0L,
    val verificationBytesTotal: Long = 0L,
    /** 恢复收尾的步骤；null 表示普通清理 */
    val cleanupStep: MigrationCleanupStep? = null,
    /** 第几次运行；每次 Worker 重新开始加一，新一轮的清理进度不会被上一轮晚到的进度压住 */
    val cleanupPass: Int = 0,
    /** 重启前屏幕上已经显示到的进度；新一轮从头计数时进度条不往回退 */
    val fractionFloor: Float = 0f
) {
    val stageProcessed: Int
        get() = when (stage) {
            MigrationStage.PREPARING -> 0
            MigrationStage.COPYING -> copiedFiles
            MigrationStage.REWRITING_METADATA -> metadataFilesProcessed
            MigrationStage.VERIFYING -> verificationFilesProcessed
            MigrationStage.CLEANING_UP -> cleanupFilesProcessed
            MigrationStage.FINALIZING -> totalFiles
        }
    val stageTotal: Int
        get() = when (stage) {
            MigrationStage.PREPARING -> totalFiles
            MigrationStage.COPYING -> totalFiles
            MigrationStage.REWRITING_METADATA -> metadataFilesTotal
            MigrationStage.VERIFYING -> verificationFilesTotal
            MigrationStage.CLEANING_UP -> cleanupFilesTotal
            MigrationStage.FINALIZING -> totalFiles
        }
    val fraction: Float
        get() {
            val copyProgress = when {
                totalFiles <= 0 -> 1f
                totalBytes > 0L -> (copiedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
                else -> (copiedFiles.toFloat() / totalFiles.toFloat()).coerceIn(0f, 1f)
            }
            val rewriteProgress = when {
                metadataFilesTotal <= 0 -> 1f
                else -> (metadataFilesProcessed.toFloat() / metadataFilesTotal.toFloat()).coerceIn(0f, 1f)
            }
            val verificationProgress = when {
                verificationBytesTotal > 0L -> {
                    (verifiedBytes.toDouble() / verificationBytesTotal.toDouble())
                        .toFloat()
                        .coerceIn(0f, 1f)
                }
                verificationFilesTotal <= 0 -> 1f
                else -> {
                    (verificationFilesProcessed.toFloat() / verificationFilesTotal.toFloat())
                        .coerceIn(0f, 1f)
                }
            }
            val cleanupProgress = when {
                cleanupFilesTotal <= 0 -> 1f
                else -> (cleanupFilesProcessed.toFloat() / cleanupFilesTotal.toFloat()).coerceIn(0f, 1f)
            }
            return when (stage) {
                MigrationStage.PREPARING -> 0.02f
                MigrationStage.COPYING -> 0.02f + copyProgress * 0.83f
                MigrationStage.REWRITING_METADATA -> 0.85f + rewriteProgress * 0.07f
                MigrationStage.VERIFYING -> 0.92f + verificationProgress * 0.05f
                MigrationStage.CLEANING_UP -> cleanupStepFraction(cleanupStep, cleanupProgress)
                MigrationStage.FINALIZING -> 1f
            }.coerceAtLeast(fractionFloor).coerceIn(0f, 1f)
        }
}

/** 恢复收尾的几个步骤各占 0.97..0.99 中的一段，步骤之间进度条只会往前走 */
private fun cleanupStepFraction(step: MigrationCleanupStep?, stepProgress: Float): Float {
    val (start, width) = when (step) {
        null -> 0.97f to 0.02f
        MigrationCleanupStep.CHECKING_TARGETS -> 0.970f to 0.004f
        MigrationCleanupStep.REPAIRING_METADATA -> 0.974f to 0.006f
        MigrationCleanupStep.RECHECKING_TARGETS -> 0.980f to 0.002f
        MigrationCleanupStep.CHECKING_SOURCES -> 0.982f to 0.002f
        MigrationCleanupStep.DELETING_SOURCES -> 0.984f to 0.006f
    }
    return start + stepProgress * width
}

internal data class OrphanMigrationReplacementRecoveryResult(
    val resolvedReferences: Set<String>,
    val unresolvedReferences: Set<String>
)

internal data class MigrationReplacementBackupCandidate(
    val backup: StoredEntry,
    val subdirectory: String?
)

internal data class MigrationRecoveryTargetResolution(
    val entry: StoredEntry?,
    val alreadyRestored: Boolean
)

internal data class ValidatedMigrationReplacementBackup(
    val actual: StoredEntry
)

/**
 * 进程重启后的活动迁移优先复用已持久化的源清单，避免再次枚举整个 SAF
 * 树。每个条目仍会在复制阶段通过后端读取，源删除和权限变化不会被静默吞掉
 */
internal data class RestoredMigrationManifest(
    val entries: List<ManagedMigrationEntry>
)

internal data class ValidatedMigrationCopyReceipts(
    val receipts: Map<String, ManagedMigrationCopyReceipt>,
    val sourceEntriesByReference: Map<String, StoredEntry>
)
