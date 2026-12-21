package moe.ouom.neriplayer.core.download.storage.migration.progress

import moe.ouom.neriplayer.core.download.MigrationCleanupStep
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationReplacementJournalPhase
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationRequest
import androidx.work.WorkInfo
import java.util.Locale
import java.util.UUID
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.MigrationProgress
import moe.ouom.neriplayer.core.download.MigrationResult
import moe.ouom.neriplayer.core.download.MigrationStage

internal data class MigrationSharedProgress(
    val processed: Int,
    val total: Int
)

fun selectActiveMigrationWorkInfo(
    workInfos: Iterable<WorkInfo>,
    preferredWorkId: String? = null,
    fallbackWorkId: String? = null
): WorkInfo? {
    val active = workInfos.filterNot { info -> info.state.isFinished }
    if (active.isEmpty()) return null

    fun findById(workId: String?): WorkInfo? {
        return workId?.trim()?.takeIf(String::isNotBlank)?.let { requestedId ->
            active.firstOrNull { info ->
                migrationWorkIdsEqual(info.id.toString(), requestedId)
            }
        }
    }

    findById(preferredWorkId)?.let { return it }
    findById(fallbackWorkId)?.let { return it }

    // WorkManager 不保证同一唯一名称返回记录的顺序
    return active.minWithOrNull(
        compareBy(
            { migrationWorkStatePriority(it.state) },
            { -it.generation },
            { -it.runAttemptCount },
            { it.id.toString().lowercase(Locale.ROOT) }
        )
    )
}

/** WorkManager 行丢失或结束时仍保留迁移横幅 */
fun shouldPreserveMigrationUiAfterWorkInfo(
    workInfoState: WorkInfo.State?,
    requestAutoResume: Boolean,
    journalPhase: ManagedMigrationReplacementJournalPhase?,
    hasPersistedRequest: Boolean,
    checkpointReadFailed: Boolean = false
): Boolean {
    if (checkpointReadFailed) return true
    if (workInfoState != null && !workInfoState.isFinished) return true
    return requestAutoResume || (
        !hasPersistedRequest &&
        journalPhase != null &&
            journalPhase != ManagedMigrationReplacementJournalPhase.DIRECTORY_COMMITTED
        )
}

fun shouldResumePersistedMigrationAfterWorkInfo(
    workInfoState: WorkInfo.State?,
    requestAutoResume: Boolean,
    journalPhase: ManagedMigrationReplacementJournalPhase?,
    hasPersistedRequest: Boolean,
    checkpointReadFailed: Boolean = false
): Boolean {
    if (workInfoState != null && !workInfoState.isFinished) return false
    if (checkpointReadFailed && !requestAutoResume && journalPhase == null) return false
    return requestAutoResume || (
        !hasPersistedRequest &&
        journalPhase != null &&
            journalPhase != ManagedMigrationReplacementJournalPhase.DIRECTORY_COMMITTED
        )
}

internal fun migrationWorkIdsEqual(left: String?, right: String?): Boolean {
    val normalizedLeft = left?.trim()?.takeIf(String::isNotBlank) ?: return false
    val normalizedRight = right?.trim()?.takeIf(String::isNotBlank) ?: return false
    if (normalizedLeft.equals(normalizedRight, ignoreCase = true)) return true
    val leftUuid = runCatching { UUID.fromString(normalizedLeft) }.getOrNull()
    val rightUuid = runCatching { UUID.fromString(normalizedRight) }.getOrNull()
    return leftUuid != null && leftUuid == rightUuid
}

internal fun shouldReplaceActiveMigrationWork(
    persistedRequest: ManagedMigrationRequest?,
    activeWorkId: String?
): Boolean {
    val persistedId = persistedRequest?.workId
    return persistedId != null &&
        activeWorkId != null &&
        !migrationWorkIdsEqual(persistedId, activeWorkId)
}

internal fun shouldSupersedePersistedMigrationRequest(
    persistedRequest: ManagedMigrationRequest?,
    requestedRequest: ManagedMigrationRequest
): Boolean {
    persistedRequest ?: return false
    return !ManagedDownloadStorage.areEquivalentDirectoryUris(
        persistedRequest.fromDirectoryUri,
        requestedRequest.fromDirectoryUri
    ) || !ManagedDownloadStorage.areEquivalentDirectoryUris(
        persistedRequest.toDirectoryUri,
        requestedRequest.toDirectoryUri
    )
}

private fun migrationWorkStatePriority(state: WorkInfo.State): Int {
    return when (state) {
        WorkInfo.State.RUNNING -> 0
        WorkInfo.State.ENQUEUED -> 1
        WorkInfo.State.BLOCKED -> 2
        else -> 3
    }
}

internal fun migrationProgressForSharedProcessing(
    progress: MigrationProgress
): MigrationSharedProgress {
    return if (
        progress.stage == MigrationStage.CLEANING_UP &&
        progress.cleanupFilesTotal > 0
    ) {
        MigrationSharedProgress(
            processed = progress.cleanupFilesProcessed.coerceAtLeast(0),
            total = progress.cleanupFilesTotal.coerceAtLeast(0)
        )
    } else {
        MigrationSharedProgress(
            processed = progress.processedFiles.coerceAtLeast(0),
            total = progress.totalFiles.coerceAtLeast(0)
        )
    }
}

/** 合并所有持久检查点，恢复后的 Worker 不让界面进度倒退 */
fun selectMigrationProgressCheckpoint(
    checkpointIds: Iterable<String>,
    readProgress: (String) -> MigrationProgress?
): MigrationProgress? {
    val candidates = checkpointIds.mapNotNull(readProgress)
    if (candidates.isEmpty()) return null
    // 先认最新的一轮，只合并这一轮的检查点；更早几轮只用来决定进度条的下限，
    // 不能拿它们的阶段和计数（尤其是"已完成"）顶掉最新一轮
    val newestPass = candidates.maxOf(MigrationProgress::cleanupPass)
    var selected: MigrationProgress? = null
    candidates.filter { it.cleanupPass == newestPass }.forEach { candidate ->
        selected = selected?.let { floor ->
            mergeMigrationProgressFloor(floor = floor, current = candidate)
        } ?: candidate
    }
    val olderShown = candidates
        .filter { it.cleanupPass < newestPass }
        .maxOfOrNull { older ->
            if (older.stage == MigrationStage.FINALIZING) older.fractionFloor else older.fraction
        }
        ?: 0f
    return selected?.let { newest ->
        newest.copy(fractionFloor = maxOf(newest.fractionFloor, olderShown))
    }
}

internal data class MigrationProgressThrottleState(
    val lastPublishedAtMs: Long = Long.MIN_VALUE,
    val lastStage: MigrationStage? = null,
    val lastPercent: Int? = null,
    val lastCleanupStep: MigrationCleanupStep? = null,
    val lastCleanupPass: Int = 0
)

internal fun shouldPublishMigrationProgress(
    progress: MigrationProgress,
    nowMs: Long,
    state: MigrationProgressThrottleState,
    minIntervalMs: Long,
    percentDelta: Int
): Boolean {
    val percent = (progress.fraction * 100f).toInt().coerceIn(0, 100)
    // 恢复收尾的步骤切换和阶段切换一样，必须马上发布，否则保存下来的进度会跳过整个步骤
    val stageChanged = progress.stage != state.lastStage ||
        progress.cleanupStep != state.lastCleanupStep ||
        progress.cleanupPass != state.lastCleanupPass
    val percentChangedEnough = state.lastPercent == null ||
        kotlin.math.abs(percent - state.lastPercent) >= percentDelta
    return state.lastPublishedAtMs == Long.MIN_VALUE ||
        stageChanged ||
        percentChangedEnough ||
        nowMs - state.lastPublishedAtMs >= minIntervalMs
}

internal fun updateMigrationProgressThrottleState(
    progress: MigrationProgress,
    nowMs: Long
): MigrationProgressThrottleState {
    return MigrationProgressThrottleState(
        lastPublishedAtMs = nowMs,
        lastStage = progress.stage,
        lastPercent = (progress.fraction * 100f).toInt().coerceIn(0, 100),
        lastCleanupStep = progress.cleanupStep,
        lastCleanupPass = progress.cleanupPass
    )
}

internal enum class MigrationCleanupWorkDecision {
    COMPLETE,
    RETRY,
    FAILURE
}

internal fun migrationCleanupWorkDecision(
    result: MigrationResult
): MigrationCleanupWorkDecision {
    return when {
        result.cleanupFailedFiles == 0 -> MigrationCleanupWorkDecision.COMPLETE
        result.hasOnlyRetryableCleanupFailures -> MigrationCleanupWorkDecision.RETRY
        else -> MigrationCleanupWorkDecision.FAILURE
    }
}
