package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationCopyReceipt
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationEntry

data class MigrationResult(
    val movedFiles: Int,
    val skippedFiles: Int,
    val cleanupFailedFiles: Int = 0,
    val cleanupRetryableFailedFiles: Int = 0
) {
    val canSwitchDirectory: Boolean
        get() = skippedFiles == 0
    val canReleasePreviousPermission: Boolean
        get() = canSwitchDirectory && cleanupFailedFiles == 0
    val hasOnlyRetryableCleanupFailures: Boolean
        get() = cleanupFailedFiles > 0 &&
            cleanupRetryableFailedFiles == cleanupFailedFiles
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
    val verificationBytesTotal: Long = 0L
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
                MigrationStage.CLEANING_UP -> 0.97f + cleanupProgress * 0.02f
                MigrationStage.FINALIZING -> 1f
            }.coerceIn(0f, 1f)
        }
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
