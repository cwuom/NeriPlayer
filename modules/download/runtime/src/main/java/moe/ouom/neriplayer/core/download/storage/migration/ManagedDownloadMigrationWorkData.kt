package moe.ouom.neriplayer.core.download.storage.migration

import androidx.work.Data
import androidx.work.workDataOf
import kotlin.math.roundToInt
import moe.ouom.neriplayer.core.download.MigrationCleanupStep
import moe.ouom.neriplayer.core.download.MigrationProgress
import moe.ouom.neriplayer.core.download.MigrationStage

internal fun migrationProgressToWorkData(
    progress: MigrationProgress
): Data {
    return workDataOf(
        ManagedDownloadMigrationWorker.KEY_PROGRESS_STAGE to progress.stage.name,
        ManagedDownloadMigrationWorker.KEY_PROGRESS_FRACTION to progress.fraction,
        ManagedDownloadMigrationWorker.KEY_PROGRESS_PROCESSED_FILES to progress.processedFiles,
        ManagedDownloadMigrationWorker.KEY_PROGRESS_TOTAL_FILES to progress.totalFiles,
        ManagedDownloadMigrationWorker.KEY_PROGRESS_COPIED_FILES to progress.copiedFiles,
        ManagedDownloadMigrationWorker.KEY_PROGRESS_COPIED_BYTES to progress.copiedBytes,
        ManagedDownloadMigrationWorker.KEY_PROGRESS_TOTAL_BYTES to progress.totalBytes,
        ManagedDownloadMigrationWorker.KEY_PROGRESS_METADATA_FILES_PROCESSED to
            progress.metadataFilesProcessed,
        ManagedDownloadMigrationWorker.KEY_PROGRESS_METADATA_FILES_TOTAL to
            progress.metadataFilesTotal,
        ManagedDownloadMigrationWorker.KEY_PROGRESS_VERIFICATION_FILES_PROCESSED to
            progress.verificationFilesProcessed,
        ManagedDownloadMigrationWorker.KEY_PROGRESS_VERIFICATION_FILES_TOTAL to
            progress.verificationFilesTotal,
        ManagedDownloadMigrationWorker.KEY_PROGRESS_VERIFIED_BYTES to progress.verifiedBytes,
        ManagedDownloadMigrationWorker.KEY_PROGRESS_VERIFICATION_BYTES_TOTAL to
            progress.verificationBytesTotal,
        ManagedDownloadMigrationWorker.KEY_PROGRESS_CLEANUP_FILES_PROCESSED to
            progress.cleanupFilesProcessed,
        ManagedDownloadMigrationWorker.KEY_PROGRESS_CLEANUP_FILES_TOTAL to
            progress.cleanupFilesTotal,
        ManagedDownloadMigrationWorker.KEY_PROGRESS_CLEANUP_STEP to
            (progress.cleanupStep?.name ?: ""),
        ManagedDownloadMigrationWorker.KEY_PROGRESS_CLEANUP_PASS to progress.cleanupPass,
        ManagedDownloadMigrationWorker.KEY_PROGRESS_FRACTION_FLOOR to progress.fractionFloor,
        ManagedDownloadMigrationWorker.KEY_PROGRESS_HAS_CURRENT_FILE to
            (progress.currentFileName != null),
        ManagedDownloadMigrationWorker.KEY_PROGRESS_CURRENT_FILE to
            (progress.currentFileName ?: "")
    )
}

fun migrationProgressFromWorkData(
    data: Data
): MigrationProgress? {
    val stage = progressStage(data) ?: return null
    val totalFiles = data.getInt(
        ManagedDownloadMigrationWorker.KEY_PROGRESS_TOTAL_FILES,
        0
    ).coerceAtLeast(0)
    val processedFiles = data.getInt(
        ManagedDownloadMigrationWorker.KEY_PROGRESS_PROCESSED_FILES,
        0
    ).coerceAtLeast(0)
    val legacyStageProcessed = inferLegacyStageProcessed(data, stage, totalFiles)
    val legacyCopiedFiles = when (stage) {
        MigrationStage.PREPARING -> 0
        MigrationStage.COPYING -> processedFiles.coerceAtMost(totalFiles)
        MigrationStage.REWRITING_METADATA,
        MigrationStage.VERIFYING,
        MigrationStage.CLEANING_UP,
        MigrationStage.FINALIZING -> totalFiles
    }
    return MigrationProgress(
        stage = stage,
        totalFiles = totalFiles,
        processedFiles = processedFiles,
        copiedFiles = data.getInt(
            ManagedDownloadMigrationWorker.KEY_PROGRESS_COPIED_FILES,
            legacyCopiedFiles
        ),
        copiedBytes = data.getLong(
            ManagedDownloadMigrationWorker.KEY_PROGRESS_COPIED_BYTES,
            0L
        ),
        totalBytes = data.getLong(
            ManagedDownloadMigrationWorker.KEY_PROGRESS_TOTAL_BYTES,
            0L
        ),
        metadataFilesProcessed = data.getInt(
            ManagedDownloadMigrationWorker.KEY_PROGRESS_METADATA_FILES_PROCESSED,
            if (stage == MigrationStage.REWRITING_METADATA) {
                legacyStageProcessed
            } else {
                0
            }
        ),
        metadataFilesTotal = data.getInt(
            ManagedDownloadMigrationWorker.KEY_PROGRESS_METADATA_FILES_TOTAL,
            if (stage == MigrationStage.REWRITING_METADATA) {
                totalFiles
            } else {
                0
            }
        ),
        cleanupFilesProcessed = data.getInt(
            ManagedDownloadMigrationWorker.KEY_PROGRESS_CLEANUP_FILES_PROCESSED,
            if (stage == MigrationStage.CLEANING_UP) {
                legacyStageProcessed
            } else {
                0
            }
        ),
        cleanupFilesTotal = data.getInt(
            ManagedDownloadMigrationWorker.KEY_PROGRESS_CLEANUP_FILES_TOTAL,
            if (stage == MigrationStage.CLEANING_UP) {
                totalFiles
            } else {
                0
            }
        ),
        currentFileName = if (
            data.keyValueMap.containsKey(
                ManagedDownloadMigrationWorker.KEY_PROGRESS_HAS_CURRENT_FILE
            )
        ) {
            data.getString(ManagedDownloadMigrationWorker.KEY_PROGRESS_CURRENT_FILE)
                .takeIf {
                    data.getBoolean(
                        ManagedDownloadMigrationWorker.KEY_PROGRESS_HAS_CURRENT_FILE,
                        false
                    )
                }
        } else {
            data.getString(ManagedDownloadMigrationWorker.KEY_PROGRESS_CURRENT_FILE)
                ?.takeIf(String::isNotBlank)
        },
        verificationFilesProcessed = data.getInt(
            ManagedDownloadMigrationWorker.KEY_PROGRESS_VERIFICATION_FILES_PROCESSED,
            if (stage == MigrationStage.VERIFYING) {
                legacyStageProcessed
            } else {
                0
            }
        ),
        verificationFilesTotal = data.getInt(
            ManagedDownloadMigrationWorker.KEY_PROGRESS_VERIFICATION_FILES_TOTAL,
            if (stage == MigrationStage.VERIFYING) {
                totalFiles
            } else {
                0
            }
        ),
        verifiedBytes = data.getLong(
            ManagedDownloadMigrationWorker.KEY_PROGRESS_VERIFIED_BYTES,
            0L
        ).coerceAtLeast(0L),
        verificationBytesTotal = data.getLong(
            ManagedDownloadMigrationWorker.KEY_PROGRESS_VERIFICATION_BYTES_TOTAL,
            0L
        ).coerceAtLeast(0L),
        cleanupStep = progressCleanupStep(data, stage),
        cleanupPass = data.getInt(ManagedDownloadMigrationWorker.KEY_PROGRESS_CLEANUP_PASS, 0)
            .coerceAtLeast(0),
        fractionFloor = progressFractionFloor(data)
    )
}

private fun progressStage(data: Data): MigrationStage? =
    data.getString(ManagedDownloadMigrationWorker.KEY_PROGRESS_STAGE)
        ?.let { name -> MigrationStage.entries.firstOrNull { stage -> stage.name == name } }

private fun progressCleanupStep(data: Data, stage: MigrationStage): MigrationCleanupStep? =
    data.getString(ManagedDownloadMigrationWorker.KEY_PROGRESS_CLEANUP_STEP)
        ?.let { name -> MigrationCleanupStep.entries.firstOrNull { it.name == name } }
        ?.takeIf { stage == MigrationStage.CLEANING_UP }

private fun progressFractionFloor(data: Data): Float =
    data.getFloat(ManagedDownloadMigrationWorker.KEY_PROGRESS_FRACTION_FLOOR, 0f)
        .takeIf { it.isFinite() }
        ?.coerceIn(0f, 1f)
        ?: 0f

private fun inferLegacyStageProcessed(
    data: Data,
    stage: MigrationStage,
    totalFiles: Int
): Int {
    if (totalFiles <= 0) return 0
    val fraction = data.getFloat(
        ManagedDownloadMigrationWorker.KEY_PROGRESS_FRACTION,
        0f
    ).coerceIn(0f, 1f)
    val stageFraction = when (stage) {
        MigrationStage.PREPARING -> 0f
        MigrationStage.COPYING -> (fraction - 0.02f) / 0.83f
        MigrationStage.REWRITING_METADATA -> (fraction - 0.85f) / 0.10f
        MigrationStage.VERIFYING -> (fraction - 0.92f) / 0.05f
        MigrationStage.CLEANING_UP -> (fraction - 0.95f) / 0.04f
        MigrationStage.FINALIZING -> 1f
    }.coerceIn(0f, 1f)
    return (stageFraction * totalFiles).roundToInt().coerceIn(0, totalFiles)
}
