package moe.ouom.neriplayer.core.download.storage.migration.progress

import moe.ouom.neriplayer.core.download.storage.MIGRATION_PROGRESS_EMIT_INTERVAL_MS
import moe.ouom.neriplayer.core.download.MigrationCleanupStep
import moe.ouom.neriplayer.core.download.MigrationProgress
import moe.ouom.neriplayer.core.download.MigrationStage

internal data class ManagedMigrationProgressEntry(
    val reference: String,
    val name: String,
    val sizeBytes: Long
)

internal class ManagedDownloadMigrationProgressTracker(
    private val totalFiles: Int,
    private val totalBytes: Long,
    private val metadataFilesTotal: Int,
    private val onProgress: (MigrationProgress) -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
    initialProgress: MigrationProgress? = null
) {
    private val lock = Any()
    private val activeCopyBytes = mutableMapOf<String, Long>()
    private val activeVerificationBytes = mutableMapOf<String, Long>()
    private val seededCopyReferences = mutableSetOf<String>()
    private val seededVerificationReferences = mutableSetOf<String>()
    private var stage: MigrationStage = MigrationStage.PREPARING
    private var currentFileName: String? = null
    private var completedCopyBytes = 0L
    private var copiedFiles = 0
    private var metadataFilesProcessed = 0
    private var verificationFilesProcessed = 0
    private var verificationFilesTotal = 0
    private var completedVerificationBytes = 0L
    private var verificationBytesTotal = 0L
    private var cleanupFilesProcessed = 0
    private var cleanupFilesTotal = 0
    private var cleanupStep: MigrationCleanupStep? = null
    // 每个跟踪器对应一次运行：比保存下来的上一轮大一
    private val runPass = (initialProgress?.cleanupPass ?: 0).coerceAtLeast(0) + 1
    // 上一轮已经显示到的进度；上一轮已完成（FINALIZING）说明这次是失败后的重试，不沿用 100%
    // 换步骤时还会抬到上一步已经显示到的位置，免得浮点误差让进度条退一点
    private var fractionFloor = initialProgress
        ?.takeIf { it.stage != MigrationStage.FINALIZING }
        ?.fraction
        ?: 0f
    private var lastVisibleFraction = 0f
    private var lastEmitAtMs = 0L
    private var lastEmittedStage: MigrationStage? = null
    private var resumeFloor = initialProgress

    fun startPreparing(fileName: String? = null) {
        synchronized(lock) {
            stage = MigrationStage.PREPARING
            currentFileName = fileName
            emitLocked(force = true)
        }
    }

    fun startCopy(entry: ManagedMigrationProgressEntry) {
        synchronized(lock) {
            stage = MigrationStage.COPYING
            currentFileName = entry.name
            activeCopyBytes.putIfAbsent(entry.reference, 0L)
            emitLocked(force = false)
        }
    }

    fun onCopyProgress(entry: ManagedMigrationProgressEntry, copiedBytes: Long) {
        synchronized(lock) {
            stage = MigrationStage.COPYING
            currentFileName = entry.name
            activeCopyBytes[entry.reference] = maxOf(
                activeCopyBytes[entry.reference] ?: 0L,
                copiedBytes.coerceAtLeast(0L)
            )
            emitLocked(force = false)
        }
    }

    /** seeds durable receipts before the first resumed copy is dispatched */
    fun seedCompletedCopies(entries: Collection<ManagedMigrationProgressEntry>) {
        synchronized(lock) {
            entries.forEach { entry ->
                if (seededCopyReferences.add(entry.reference)) {
                    copiedFiles++
                    completedCopyBytes += entry.sizeBytes.coerceAtLeast(0L)
                }
            }
            emitLocked(force = true)
        }
    }

    /** removes a seed when the provider fingerprint no longer matches */
    fun unseedCopy(entry: ManagedMigrationProgressEntry) {
        synchronized(lock) {
            if (seededCopyReferences.remove(entry.reference)) {
                copiedFiles = (copiedFiles - 1).coerceAtLeast(0)
                completedCopyBytes = (completedCopyBytes - entry.sizeBytes.coerceAtLeast(0L))
                    .coerceAtLeast(0L)
                emitLocked(force = true)
            }
        }
    }

    fun completeCopy(entry: ManagedMigrationProgressEntry) {
        synchronized(lock) {
            stage = MigrationStage.COPYING
            currentFileName = entry.name
            val observedBytes = activeCopyBytes.remove(entry.reference)?.coerceAtLeast(0L) ?: 0L
            if (!seededCopyReferences.remove(entry.reference)) {
                val finishedBytes = maxOf(observedBytes, entry.sizeBytes.coerceAtLeast(0L))
                completedCopyBytes += finishedBytes
                copiedFiles++
            }
            emitLocked(force = false)
        }
    }

    fun failCopy(entry: ManagedMigrationProgressEntry) {
        synchronized(lock) {
            currentFileName = entry.name
            emitLocked(force = false)
        }
    }

    fun startRewrite(fileName: String?) {
        synchronized(lock) {
            stage = MigrationStage.REWRITING_METADATA
            currentFileName = fileName
            emitLocked(force = false)
        }
    }

    fun finishRewrite(fileName: String?) {
        synchronized(lock) {
            stage = MigrationStage.REWRITING_METADATA
            currentFileName = fileName
            metadataFilesProcessed++
            emitLocked(force = false)
        }
    }

    fun startVerification(entries: List<ManagedMigrationProgressEntry>) {
        synchronized(lock) {
            stage = MigrationStage.VERIFYING
            verificationFilesProcessed = 0
            verificationFilesTotal = entries.size
            completedVerificationBytes = 0L
            verificationBytesTotal = entries.sumOf { entry ->
                entry.sizeBytes.coerceAtLeast(0L)
            }
            activeVerificationBytes.clear()
            currentFileName = entries.firstOrNull()?.name
            emitLocked(force = true)
        }
    }

    /** publishes already verified receipts without waiting for every skip callback */
    fun seedVerifiedEntries(entries: Collection<ManagedMigrationProgressEntry>) {
        synchronized(lock) {
            entries.forEach { entry ->
                if (seededVerificationReferences.add(entry.reference)) {
                    verificationFilesProcessed = (verificationFilesProcessed + 1)
                        .coerceAtMost(verificationFilesTotal)
                    completedVerificationBytes += entry.sizeBytes.coerceAtLeast(0L)
                }
            }
            emitLocked(force = true)
        }
    }

    fun startVerificationEntry(entry: ManagedMigrationProgressEntry) {
        synchronized(lock) {
            stage = MigrationStage.VERIFYING
            currentFileName = entry.name
            activeVerificationBytes.putIfAbsent(entry.reference, 0L)
            emitLocked(force = false)
        }
    }

    fun onVerificationProgress(entry: ManagedMigrationProgressEntry, verifiedBytes: Long) {
        synchronized(lock) {
            stage = MigrationStage.VERIFYING
            currentFileName = entry.name
            val boundedBytes = verifiedBytes.coerceAtLeast(0L).let { observed ->
                if (entry.sizeBytes > 0L) observed.coerceAtMost(entry.sizeBytes) else observed
            }
            activeVerificationBytes[entry.reference] = maxOf(
                activeVerificationBytes[entry.reference] ?: 0L,
                boundedBytes
            )
            emitLocked(force = false)
        }
    }

    fun finishVerification(entry: ManagedMigrationProgressEntry) {
        synchronized(lock) {
            stage = MigrationStage.VERIFYING
            currentFileName = entry.name
            val observedBytes = activeVerificationBytes.remove(entry.reference)
                ?.coerceAtLeast(0L)
                ?: 0L
            if (!seededVerificationReferences.remove(entry.reference)) {
                completedVerificationBytes += maxOf(
                    observedBytes,
                    entry.sizeBytes.coerceAtLeast(0L)
                )
                verificationFilesProcessed = (verificationFilesProcessed + 1)
                    .coerceAtMost(verificationFilesTotal)
            }
            emitLocked(force = verificationFilesProcessed >= verificationFilesTotal)
        }
    }

    fun startCleanup(totalEntries: Int, fileName: String?) {
        synchronized(lock) {
            // a null file name is the existing batch boundary emitted before
            // source cleanup; reset so replacement cleanup cannot leak counts
            // into the next cleanup pass
            val resetBatch =
                stage != MigrationStage.CLEANING_UP ||
                    fileName == null
            if (resetBatch) {
                cleanupFilesProcessed = 0
            }
            stage = MigrationStage.CLEANING_UP
            cleanupFilesTotal = totalEntries
            currentFileName = fileName
            emitLocked(force = resetBatch)
        }
    }

    fun finishCleanup(fileName: String?) {
        synchronized(lock) {
            stage = MigrationStage.CLEANING_UP
            currentFileName = fileName
            cleanupFilesProcessed = if (cleanupFilesTotal > 0) {
                (cleanupFilesProcessed + 1).coerceAtMost(cleanupFilesTotal)
            } else {
                0
            }
            emitLocked(force = cleanupFilesProcessed >= cleanupFilesTotal)
        }
    }

    /** 恢复收尾进入新的步骤：计数从零开始，总数是这一步要处理的条目数 */
    fun startCleanupStep(step: MigrationCleanupStep, totalEntries: Int) {
        synchronized(lock) {
            fractionFloor = maxOf(fractionFloor, lastVisibleFraction)
            stage = MigrationStage.CLEANING_UP
            cleanupStep = step
            cleanupFilesProcessed = 0
            cleanupFilesTotal = totalEntries.coerceAtLeast(0)
            currentFileName = null
            emitLocked(force = true)
        }
    }

    /** 当前恢复收尾步骤完成一个条目；可以从多个线程调用 */
    fun advanceCleanupStep(fileName: String?) {
        synchronized(lock) {
            stage = MigrationStage.CLEANING_UP
            currentFileName = fileName
            cleanupFilesProcessed = (cleanupFilesProcessed + 1).coerceAtMost(cleanupFilesTotal)
            emitLocked(force = cleanupFilesProcessed >= cleanupFilesTotal)
        }
    }

    fun finishAll() {
        synchronized(lock) {
            stage = MigrationStage.FINALIZING
            currentFileName = null
            emitLocked(force = true)
        }
    }

    private fun emitLocked(force: Boolean) {
        val now = nowMs()
        val stageChanged = stage != lastEmittedStage
        if (!force && !stageChanged && now - lastEmitAtMs < MIGRATION_PROGRESS_EMIT_INTERVAL_MS) {
            return
        }
        lastEmitAtMs = now
        lastEmittedStage = stage
        val inFlightBytes = activeCopyBytes.values.sum()
        val inFlightVerificationBytes = activeVerificationBytes.values.sum()
        val currentProgress = MigrationProgress(
            stage = stage,
            totalFiles = totalFiles,
            processedFiles = when (stage) {
                MigrationStage.PREPARING -> 0
                MigrationStage.COPYING -> copiedFiles
                // metadata, verification, and cleanup operate on entries that
                // were already counted by copying; their detailed counters
                // remain available through stageProcessed/stageTotal
                MigrationStage.REWRITING_METADATA,
                MigrationStage.VERIFYING,
                MigrationStage.CLEANING_UP -> copiedFiles
                MigrationStage.FINALIZING -> totalFiles
            }.coerceAtMost(totalFiles),
            copiedFiles = copiedFiles,
            copiedBytes = completedCopyBytes + inFlightBytes,
            totalBytes = totalBytes,
            metadataFilesProcessed = metadataFilesProcessed,
            metadataFilesTotal = metadataFilesTotal,
            cleanupFilesProcessed = cleanupFilesProcessed,
            cleanupFilesTotal = cleanupFilesTotal,
            currentFileName = currentFileName,
            verificationFilesProcessed = verificationFilesProcessed,
            verificationFilesTotal = verificationFilesTotal,
            verifiedBytes = completedVerificationBytes + inFlightVerificationBytes,
            verificationBytesTotal = verificationBytesTotal,
            cleanupStep = cleanupStep.takeIf { stage == MigrationStage.CLEANING_UP },
            cleanupPass = runPass,
            fractionFloor = fractionFloor
        )
        val floor = resumeFloor
        val visibleProgress = mergeMigrationProgressFloor(floor, currentProgress)
        if (floor != null && isMigrationProgressAtLeast(currentProgress, floor)) {
            resumeFloor = null
        }
        lastVisibleFraction = visibleProgress.fraction
        onProgress(visibleProgress)
    }
}

fun mergeMigrationProgressFloor(
    floor: MigrationProgress?,
    current: MigrationProgress
): MigrationProgress {
    floor ?: return current
    // 不同轮之间不论阶段，一律以较新的一轮为准：旧一轮的"已完成"或收尾步骤不能压住新一轮的重试，
    // 新一轮的进度也不能被旧一轮顶回去；旧一轮已经显示到的位置只作为进度条下限（旧的"已完成"只算它自己的下限）
    if (current.cleanupPass != floor.cleanupPass) {
        val newer = if (current.cleanupPass > floor.cleanupPass) current else floor
        val older = if (newer === current) floor else current
        val olderShown = if (older.stage == MigrationStage.FINALIZING) older.fractionFloor else older.fraction
        return newer.copy(fractionFloor = maxOf(newer.fractionFloor, olderShown))
            .boundedMigrationProgress()
    }
    // 同一轮里"已完成"是终点，晚到的中间进度不能把它顶掉
    if (floor.stage == MigrationStage.FINALIZING) return floor
    if (current.stage == MigrationStage.FINALIZING) return current
    if (current.stage == MigrationStage.CLEANING_UP && floor.stage == MigrationStage.CLEANING_UP) {
        val order = compareCleanupOrder(current, floor)
        if (order != 0) {
            // 换了一轮或换了步骤：计数属于不同的步骤，不能取最大值混在一起，
            // 以更新的那一轮、那一步为准；进度条停在已经显示到的位置，不往回退
            val newer = if (order > 0) current else floor
            val older = if (order > 0) floor else current
            return newer.copy(
                fractionFloor = maxOf(newer.fractionFloor, older.fraction),
                totalFiles = maxOf(current.totalFiles, floor.totalFiles).coerceAtLeast(0),
                totalBytes = maxOf(current.totalBytes, floor.totalBytes).coerceAtLeast(0L),
                processedFiles = maxOf(current.processedFiles, floor.processedFiles).coerceAtLeast(0),
                copiedFiles = maxOf(current.copiedFiles, floor.copiedFiles).coerceAtLeast(0),
                copiedBytes = maxOf(current.copiedBytes, floor.copiedBytes).coerceAtLeast(0L)
            ).boundedMigrationProgress()
        }
    }
    if (current.stage.ordinal >= floor.stage.ordinal) {
        return current.copy(
            fractionFloor = maxOf(current.fractionFloor, floor.fractionFloor),
            totalFiles = maxOf(current.totalFiles, floor.totalFiles).coerceAtLeast(0),
            processedFiles = maxOf(current.processedFiles, floor.processedFiles)
                .coerceAtLeast(0)
                .coerceAtMost(maxOf(current.totalFiles, floor.totalFiles).coerceAtLeast(0)),
            copiedFiles = maxOf(current.copiedFiles, floor.copiedFiles).coerceAtLeast(0),
            copiedBytes = maxOf(current.copiedBytes, floor.copiedBytes).coerceAtLeast(0L),
            totalBytes = maxOf(current.totalBytes, floor.totalBytes).coerceAtLeast(0L),
            metadataFilesProcessed = maxOf(
                current.metadataFilesProcessed,
                floor.metadataFilesProcessed
            ).coerceAtLeast(0),
            metadataFilesTotal = maxOf(current.metadataFilesTotal, floor.metadataFilesTotal)
                .coerceAtLeast(0),
            cleanupFilesProcessed = maxOf(
                current.cleanupFilesProcessed,
                floor.cleanupFilesProcessed
            ).coerceAtLeast(0),
            cleanupFilesTotal = maxOf(current.cleanupFilesTotal, floor.cleanupFilesTotal)
                .coerceAtLeast(0),
            currentFileName = current.currentFileName,
            verificationFilesProcessed = maxOf(
                current.verificationFilesProcessed,
                floor.verificationFilesProcessed
            ).coerceAtLeast(0),
            verificationFilesTotal = maxOf(
                current.verificationFilesTotal,
                floor.verificationFilesTotal
            ).coerceAtLeast(0),
            verifiedBytes = maxOf(current.verifiedBytes, floor.verifiedBytes).coerceAtLeast(0L),
            verificationBytesTotal = maxOf(
                current.verificationBytesTotal,
                floor.verificationBytesTotal
            ).coerceAtLeast(0L)
        ).boundedMigrationProgress()
    }
    return floor.copy(
        totalFiles = maxOf(current.totalFiles, floor.totalFiles).coerceAtLeast(0),
        totalBytes = maxOf(current.totalBytes, floor.totalBytes).coerceAtLeast(0L),
        currentFileName = floor.currentFileName
    ).boundedMigrationProgress()
}

private fun isMigrationProgressAtLeast(
    current: MigrationProgress,
    floor: MigrationProgress
): Boolean {
    if (current.stage.ordinal > floor.stage.ordinal) return true
    if (current.stage != floor.stage) return false
    return when (floor.stage) {
        MigrationStage.PREPARING -> true
        MigrationStage.COPYING ->
            current.copiedFiles >= floor.copiedFiles &&
                current.copiedBytes >= floor.copiedBytes
        MigrationStage.REWRITING_METADATA ->
            current.metadataFilesProcessed >= floor.metadataFilesProcessed
        MigrationStage.VERIFYING ->
            current.verificationFilesProcessed >= floor.verificationFilesProcessed &&
                current.verifiedBytes >= floor.verifiedBytes
        MigrationStage.CLEANING_UP -> {
            val order = compareCleanupOrder(current, floor)
            order > 0 || order == 0 && current.cleanupFilesProcessed >= floor.cleanupFilesProcessed
        }
        MigrationStage.FINALIZING -> true
    }
}

/**
 * 先比第几轮运行，再比同一轮里的步骤（普通清理没有步骤，排在最前）。两个方向的结果对称，
 * 旧 Worker 晚到的进度不会压住新 Worker
 */
private fun compareCleanupOrder(current: MigrationProgress, floor: MigrationProgress): Int {
    val pass = current.cleanupPass.compareTo(floor.cleanupPass)
    if (pass != 0) return pass
    val currentStep = current.cleanupStep?.ordinal ?: -1
    val floorStep = floor.cleanupStep?.ordinal ?: -1
    return currentStep.compareTo(floorStep)
}

private fun MigrationProgress.boundedMigrationProgress():
    MigrationProgress {
    val boundedTotalFiles = totalFiles.coerceAtLeast(0)
    val boundedMetadataTotal = metadataFilesTotal.coerceAtLeast(0)
    val boundedVerificationTotal = verificationFilesTotal.coerceAtLeast(0)
    val boundedCleanupTotal = cleanupFilesTotal.coerceAtLeast(0)
    return copy(
        totalFiles = boundedTotalFiles,
        processedFiles = processedFiles.coerceAtLeast(0).coerceAtMost(boundedTotalFiles),
        copiedFiles = copiedFiles.coerceAtLeast(0).coerceAtMost(boundedTotalFiles),
        copiedBytes = copiedBytes.coerceAtLeast(0L),
        totalBytes = totalBytes.coerceAtLeast(0L),
        metadataFilesProcessed = metadataFilesProcessed.coerceAtLeast(0)
            .coerceAtMost(boundedMetadataTotal),
        metadataFilesTotal = boundedMetadataTotal,
        cleanupFilesProcessed = cleanupFilesProcessed.coerceAtLeast(0)
            .coerceAtMost(boundedCleanupTotal),
        cleanupFilesTotal = boundedCleanupTotal,
        verificationFilesProcessed = verificationFilesProcessed.coerceAtLeast(0)
            .coerceAtMost(boundedVerificationTotal),
        verificationFilesTotal = boundedVerificationTotal,
        verifiedBytes = verifiedBytes.coerceAtLeast(0L),
        verificationBytesTotal = verificationBytesTotal.coerceAtLeast(0L),
        currentFileName = currentFileName?.trim()?.takeIf(String::isNotBlank)
    )
}
