package moe.ouom.neriplayer.core.download.manager.batch.request

import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.download.manager.runtime.settleAlreadyDownloadedOperation
import android.content.Context
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.PendingDownloadRecoveryDirectSettlement
import moe.ouom.neriplayer.core.download.RecoveryDirectSettlementResult
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.generation.DownloadRequestGenerationTracker
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.batch.DOWNLOAD_TASK_COMPLETED_RETENTION_MS
import moe.ouom.neriplayer.core.download.manager.state.DownloadProgressCheckpointState
import moe.ouom.neriplayer.core.download.presentation.shouldApplyTaskMutation
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.clearPendingDownloadQueue as clearStoredPendingDownloadQueue
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.deleteWorkingDownloadArtifacts
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.removePendingDownloadQueueEntries
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.removePendingDownloadQueueOperationIds
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.upsertPendingDownloadQueue
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection

internal fun rememberPendingDownloadQueue(
    context: Context,
    songs: List<SongItem>,
    userInitiated: Boolean = false,
    requiresWifiNetwork: Boolean = true,
    downloadAudioQuality: DownloadAudioQualitySelection? = null
): List<String> {
    if (songs.isEmpty()) {
        return emptyList()
    }
    val appContext = context.applicationContext
    return songs.distinctBy(SongItem::stableKey).flatMap { song ->
        PersistentDownloadClearFenceStore.withSchedulingPermit(
            context = appContext,
            onFenceActive = { emptyList() },
            stableKey = song.stableKey()
        ) {
            upsertPendingDownloadQueue(
                context = appContext,
                songs = listOf(song),
                userInitiated = userInitiated,
                requiresWifiNetwork = requiresWifiNetwork,
                downloadAudioQuality = downloadAudioQuality
            )
        }
    }
}

internal fun forgetPendingDownloadQueueEntries(
    context: Context,
    songKeys: Collection<String>
) {
    val keys = songKeys.filter(String::isNotBlank)
    if (keys.isEmpty()) {
        return
    }
    removePendingDownloadQueueEntries(context, keys)
}

internal suspend fun purgeSettledRecoveryEntries(
    context: Context,
    operationIds: Collection<String>,
    songKeys: Collection<String>
) {
    val ids = operationIds
        .map(String::trim)
        .filter(String::isNotBlank)
        .distinct()
    if (ids.isEmpty()) {
        // 没有稳定 operation 身份时宁可留下旧队列，下一轮恢复仍可重新判定，
        // 也不能按 stable key 抹掉刚创建的替代请求
        if (songKeys.any(String::isNotBlank)) {
            NPLogger.d(
                TAG,
                "恢复收尾缺少 operation 身份，保留持久队列: " +
                    "songs=${songKeys.count(String::isNotBlank)}"
            )
        }
        return
    }
    removePendingDownloadQueueOperationIds(
        context = context,
        operationIds = ids
    )
    DownloadExecutionRoomStore.purgeCancelledOperationIds(
        context = context,
        operationIds = ids
    )
}

internal fun forgetPendingDownloadQueueEntriesForOperation(
    context: Context,
    songKey: String,
    operationId: String?
) {
    val normalizedOperationId = operationId
        ?.trim()
        ?.takeIf(String::isNotBlank)
    if (normalizedOperationId != null) {
        removePendingDownloadQueueOperationIds(
            context = context,
            operationIds = setOf(normalizedOperationId)
        )
        return
    }
    val currentOperationId = runCatching {
        DownloadExecutionHosts.default.operationIdForSong(
            context = context,
            songKey = songKey
        )
    }.logFallback(TAG) { "移除队列前查询下载任务失败: songKey=$songKey" }.getOrNull()
        ?.trim()
        ?.takeIf(String::isNotBlank)
    if (currentOperationId != null) {
        removePendingDownloadQueueOperationIds(
            context = context,
            operationIds = setOf(currentOperationId)
        )
    } else {
        NPLogger.d(
            TAG,
            "完成收尾缺少 operation 身份，保留持久队列等待恢复: songKey=$songKey"
        )
    }
}

internal fun clearPendingDownloadQueue(
    context: Context,
    stableKeys: Collection<String>? = null
) {
    if (stableKeys == null) {
        // 使用导入别名调用存储实现，避免回调到带默认参数的同名函数
        clearStoredPendingDownloadQueue(context)
    } else {
        removePendingDownloadQueueEntries(context, stableKeys)
    }
}

internal class DownloadBatchRequests(
    private val scope: CoroutineScope,
    private val admission: DownloadAdmission,
    private val taskStore: DownloadTaskStore,
    private val requestGenerationTracker: DownloadRequestGenerationTracker,
    private val progressCheckpoints: DownloadProgressCheckpointState
) {
    fun scheduleCompletedTaskRemoval(
        context: Context,
        songKey: String,
        expectedAttemptId: Long? = null,
        admissionTicket: Long? = null,
        operationId: String? = null
    ) {
        val appContext = context.applicationContext
        val capturedAdmissionTicket = admissionTicket
            ?: admission.openDownloadAdmissionTicketOrNull(
                context = appContext,
                stableKey = songKey
            )
            ?: return
        scope.launch {
            delay(DOWNLOAD_TASK_COMPLETED_RETENTION_MS.milliseconds)
            // 收尾阶段又写回过进度，不删的话每完成一首都多留一条，之后每次更新都要整份复制
            progressCheckpoints.latestProgressStore.remove(operationId)
            admission.admitDownloadMutation(
                context = appContext,
                admissionTicket = capturedAdmissionTicket,
                stableKey = songKey
            ) {
                val task = taskStore.findTask(songKey) ?: return@admitDownloadMutation
                if (
                    shouldApplyTaskMutation(task, expectedAttemptId) &&
                    task.status == DownloadStatus.COMPLETED
                ) {
                    taskStore.removeDownloadTask(songKey, expectedAttemptId = expectedAttemptId)
                }
            }
        }
    }

    fun beginDownloadRequestGeneration(songs: Collection<SongItem>): Long {
        val snapshot = requestGenerationTracker.begin(songs)
        NPLogger.d(TAG, "登记下载请求代际: generation=${snapshot.generation}, songs=${snapshot.songCount}")
        return snapshot.generation
    }

    fun reuseOrBeginDownloadRequestGeneration(
        song: SongItem,
        attemptId: Long
    ): Long {
        val songKey = song.stableKey()
        val reuseCurrent = taskStore.isDownloadAttemptActive(
            songKey = songKey,
            expectedAttemptId = attemptId
        )
        val currentGeneration = requestGenerationTracker.currentGeneration(songKey)
        val generation = requestGenerationTracker.reuseOrBegin(
            song = song,
            reuseCurrent = reuseCurrent
        )
        if (reuseCurrent && currentGeneration != null) {
            NPLogger.d(
                TAG,
                "复用下载请求代际: generation=$generation, song=${song.name}"
            )
        } else {
            NPLogger.d(TAG, "登记下载请求代际: generation=$generation, songs=1")
        }
        return generation
    }

    suspend fun settlePendingDownloadRecoveryDirectHits(
        context: Context,
        settlements: Collection<PendingDownloadRecoveryDirectSettlement>
    ): RecoveryDirectSettlementResult {
        val settledSongKeys = linkedSetOf<String>()
        val settledOperationIds = linkedSetOf<String>()
        val failedSongKeys = linkedSetOf<String>()
        settlements.forEach { settlement ->
            val settled = settleAlreadyDownloadedOperation(
                context = context,
                song = settlement.song,
                operationId = settlement.operationId,
                expectedAttemptId = settlement.attemptId,
                reason = "RECOVERY_ALREADY_PRESENT"
            )
            if (settled) {
                settledSongKeys += settlement.song.stableKey()
                settledOperationIds += settlement.operationId
                settlement.workingFile?.let(::deleteWorkingDownloadArtifacts)
            } else {
                failedSongKeys += settlement.song.stableKey()
                NPLogger.w(
                    TAG,
                    "恢复命中已下载音频但 operation CAS 未完成，保留队列证据: " +
                        "song=${settlement.song.name}, operationId=${settlement.operationId}"
                )
            }
        }
        return RecoveryDirectSettlementResult(
            settledSongKeys = settledSongKeys,
            settledOperationIds = settledOperationIds,
            failedSongKeys = failedSongKeys
        )
    }

    fun forgetPendingDownloadQueueEntriesIfCurrent(
        context: Context,
        songKeys: Collection<String>,
        generation: Long
    ) {
        val currentKeys = songKeys
            .filter(String::isNotBlank)
            .filter { songKey -> requestGenerationTracker.isCurrent(songKey, generation) }
        if (currentKeys.isEmpty()) {
            val requestedCount = songKeys.count { it.isNotBlank() }
            if (requestedCount > 0) {
                NPLogger.d(TAG, "跳过过期队列移除: generation=$generation, requested=$requestedCount")
            }
            return
        }
        forgetPendingDownloadQueueEntries(context, currentKeys)
    }
}
