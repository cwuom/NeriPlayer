package moe.ouom.neriplayer.core.download.manager.catalog

import android.content.Context
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.ActiveProgressCheckpointBinding
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.PendingProgressCheckpoint
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.batch.BatchMemberSettlementPort
import moe.ouom.neriplayer.core.download.manager.batch.BatchMemberStallSettlement
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchPresentation
import moe.ouom.neriplayer.core.download.manager.batch.presentation.DownloadBatchMemberPersistence
import moe.ouom.neriplayer.core.download.manager.state.DownloadProgressCheckpointState
import moe.ouom.neriplayer.core.download.policy.resolveRecoveredDownloadProgress
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressPolicy
import moe.ouom.neriplayer.core.player.download.progress.AudioDownloadProgressStore
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.BatchDownloadOverallProgress
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadTask

internal const val DOWNLOAD_PROGRESS_CHECKPOINT_COALESCE_MS = 120L

private fun DownloadProgress.checkpointBytes(): Long? =
    if (stage == DownloadStage.TRANSFERRING) durableBytesRead?.coerceAtLeast(0L) else bytesRead.coerceAtLeast(0L)

private suspend fun writeProgressCheckpoint(checkpoint: PendingProgressCheckpoint, bytes: Long): Boolean =
    DownloadExecutionRoomStore.checkpointProgress(
        context = checkpoint.context,
        operationId = checkpoint.binding.operationId,
        stableKey = checkpoint.progress.songKey,
        attemptId = checkpoint.binding.attemptId,
        bytesWritten = bytes,
        totalBytes = checkpoint.progress.totalBytes
    )

internal class DownloadProgressController(
    private val scope: CoroutineScope,
    private val taskStore: DownloadTaskStore,
    private val progressCheckpoints: DownloadProgressCheckpointState,
    private val admission: DownloadAdmission,
    private val batchPresentation: DownloadBatchPresentation,
    private val members: DownloadBatchMemberPersistence,
    private val applicationContext: () -> Context,
    private val audioProgress: () -> AudioDownloadProgressStore,
    private val stallSettlementPort: BatchMemberSettlementPort,
    private val writeCheckpoint: suspend (PendingProgressCheckpoint, Long) -> Boolean = ::writeProgressCheckpoint
) {
    fun observeDownloadProgress(
        activeDownloadOperationsFlow: StateFlow<Boolean>,
        batchDownloadProgressFlow: StateFlow<BatchDownloadOverallProgress?>
    ) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // 启动时只回放一次快照，运行中消费增量，避免每次更新扫描全量 operation
            audioProgress().latestProgressSnapshot().forEach { progress ->
                updateDownloadProgress(progress)
            }
            audioProgress().latestProgressEvents.collect { progress ->
                updateDownloadProgress(progress)
            }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // 增量事件可能在高峰期丢弃，低频快照负责有界补偿而不是忙等
            audioProgress().latestProgressByOperation.collect {
                latestProgress ->
                latestProgress.values.forEach { progress ->
                    updateDownloadProgress(progress)
                }
            }
        }
        BatchMemberStallSettlement(stallSettlementPort).observe(
            scope = scope,
            activeDownloads = activeDownloadOperationsFlow,
            batchProgress = batchDownloadProgressFlow,
            context = { applicationContext() }
        )
    }

    fun enqueueProgressCheckpoint(
        context: Context,
        progress: DownloadProgress,
        binding: ActiveProgressCheckpointBinding
    ) {
        val key = "${binding.operationId}:${binding.attemptId}:${progress.songKey}"
        progressCheckpoints.enqueueCheckpoint(
            key = key,
            checkpoint = PendingProgressCheckpoint(
                context = context.applicationContext,
                progress = progress,
                binding = binding
            )
        ) {
            scope.launch {
                delay(DOWNLOAD_PROGRESS_CHECKPOINT_COALESCE_MS.milliseconds)
                flushProgressCheckpoints()
            }
        }
    }

    suspend fun flushProgressCheckpoints() {
        while (true) {
            val pending = progressCheckpoints.drainCheckpointsOrRetireWriter() ?: return
            pending.forEach { checkpoint ->
                val currentBinding = progressCheckpoints.binding(
                    checkpoint.progress.songKey
                )
                if (currentBinding !== checkpoint.binding) {
                    return@forEach
                }
                val ticket = checkpoint.binding.admissionTicket
                if (
                    ticket != null &&
                    !admission.isDownloadAdmissionTicketCurrent(
                        context = checkpoint.context,
                        admissionTicket = ticket,
                        stableKey = checkpoint.progress.songKey,
                        operationId = checkpoint.binding.operationId
                    )
                ) {
                    return@forEach
                }
                val progress = checkpoint.progress
                val bytesToPersist = progress.checkpointBytes() ?: return@forEach
                val previous = checkpoint.binding.lastPersisted
                if (previous != null && previous.songKey == progress.songKey &&
                    previous.transferGeneration == progress.transferGeneration &&
                    previous.checkpointBytes() == bytesToPersist && previous.totalBytes == progress.totalBytes
                ) return@forEach
                runCatching {
                    if (writeCheckpoint(checkpoint, bytesToPersist)) {
                        checkpoint.binding.lastPersisted = progress
                    }
                }.onFailure { error ->
                    NPLogger.w(
                        TAG,
                        "写入下载进度检查点失败: operationId=" +
                            "${checkpoint.binding.operationId}, " +
                            "songKey=${checkpoint.progress.songKey}, " +
                            "error=${error.message}",
                        error
                    )
                }
            }
            // 由下一轮 drain 在同一把锁内判空和注销，避免漏掉并发入队的最后一次推进
            if (progressCheckpoints.hasPendingCheckpoints()) {
                delay(DOWNLOAD_PROGRESS_CHECKPOINT_COALESCE_MS.milliseconds)
            }
        }
    }

    suspend fun persistLatestProgressCheckpointNow(
        context: Context,
        songKey: String,
        binding: ActiveProgressCheckpointBinding
    ) {
        val currentBinding = progressCheckpoints.binding(songKey)
        if (currentBinding !== binding) return
        val progress = audioProgress().latestProgressForSong(
            songKey = songKey,
            attemptId = binding.attemptId,
            operationId = binding.operationId
        ) ?: progressCheckpoints.latestProgressStore.latest(binding.operationId) ?: return
        if (progress.songKey != songKey || progress.attemptId != binding.attemptId ||
            progress.operationId != binding.operationId
        ) return
        val bytesToPersist = progress.checkpointBytes() ?: return
        runCatching {
            val checkpoint = PendingProgressCheckpoint(context.applicationContext, progress, binding)
            if (writeCheckpoint(checkpoint, bytesToPersist)) binding.lastPersisted = progress
        }.onFailure { error ->
            NPLogger.w(
                TAG,
                "退出前写入下载进度检查点失败: operationId=${binding.operationId}, " +
                    "songKey=$songKey, error=${error.message}",
                error
            )
        }
    }

    fun updateDownloadProgress(progress: DownloadProgress) {
        val appContext = applicationContext()
        val binding = progressCheckpoints.binding(progress.songKey)
        if (binding != null) {
            if (
                progress.attemptId != binding.attemptId ||
                    progress.operationId != binding.operationId ||
                    (binding.admissionTicket != null &&
                        !admission.isDownloadAdmissionTicketCurrent(
                            context = appContext,
                            admissionTicket = binding.admissionTicket,
                            stableKey = progress.songKey,
                            operationId = binding.operationId
                        ))
            ) {
                return
            }
        }
        val latestProgress = progressCheckpoints.latestProgressStore.record(progress)
        val taskProgressAccepted = taskStore.updateProgress(latestProgress)
        val effectiveProgress = taskStore.findTask(progress.songKey)
            ?.progress
            ?.takeIf { stored ->
                stored.attemptId == latestProgress.attemptId
            }
            ?: latestProgress
        if (taskProgressAccepted) {
            batchPresentation.updateBatchDownloadPresentationProgress(effectiveProgress)
            members.persistBatchMemberProgress(appContext, effectiveProgress)
        }
        val currentBinding = progressCheckpoints.binding(progress.songKey)
            ?: return
        if (
            currentBinding !== binding ||
            currentBinding.attemptId != latestProgress.attemptId ||
            currentBinding.operationId != latestProgress.operationId ||
            (currentBinding.admissionTicket != null &&
                !admission.isDownloadAdmissionTicketCurrent(
                    context = appContext,
                    admissionTicket = currentBinding.admissionTicket,
                    stableKey = latestProgress.songKey,
                    operationId = currentBinding.operationId
                ))
        ) {
            return
        }
        enqueueProgressCheckpoint(appContext, latestProgress, currentBinding)
    }

    suspend fun restoreTaskProgressCheckpoint(
        context: Context,
        song: SongItem,
        binding: ActiveProgressCheckpointBinding
    ) {
        val songKey = song.stableKey()
        val checkpoint = DownloadExecutionRoomStore.readProgressCheckpoint(
            context = context,
            operationId = binding.operationId,
            stableKey = songKey,
            attemptId = binding.attemptId
        ) ?: return
        // 启动阶段已经一次性建立工作文件快照，按 operation 优先回填，避免
        // 每首歌重复枚举 staging 目录并让大量任务退回到 0
        val durableBytes = progressCheckpoints.pendingWorkingProgressSnapshot
            .workingFileBytes(
                operationId = binding.operationId,
                stableKey = songKey
            )
        val restoredProgress = resolveRecoveredDownloadProgress(
            workingFileBytes = durableBytes,
            checkpointTotalBytes = checkpoint.totalBytes,
            checkpointBytesWritten = checkpoint.bytesWritten
        ) ?: return
        val restoredDownloadProgress = DownloadProgress(
                songKey = songKey,
                songId = song.id,
                fileName = song.name,
                bytesRead = restoredProgress.bytesRead,
                totalBytes = restoredProgress.totalBytes,
                speedBytesPerSec = 0L,
                attemptId = binding.attemptId,
                operationId = binding.operationId
            )
        progressCheckpoints.latestProgressStore.record(restoredDownloadProgress)
        if (!taskStore.restoreProgress(restoredDownloadProgress)) {
            return
        }
        taskStore.findTask(songKey)
            ?.progress
            ?.takeIf { progress -> progress.attemptId == binding.attemptId }
            ?.let(batchPresentation::updateBatchDownloadPresentationProgress)
    }
}

internal class DownloadProgressProjection(
    private val progressCheckpoints: DownloadProgressCheckpointState
) {
    fun overlayLatestProgress(
        tasks: List<DownloadTask>,
        latestProgress: Map<String, DownloadProgress>
    ): List<DownloadTask> {
        if (tasks.isEmpty() || latestProgress.isEmpty()) {
            return tasks
        }
        // 大多数任务没有在传输，先按 attempt 排除，不必为每个任务都翻一遍进度
        val attemptIds = latestProgress.values.mapTo(HashSet()) { progress -> progress.attemptId }
        val hasUnownedProgress = null in attemptIds
        var changed = false
        val overlaidTasks = tasks.map { task ->
            if (!hasUnownedProgress && task.attemptId !in attemptIds) return@map task
            val matchingProgress = latestProgressForTask(task, latestProgress)
                ?: return@map task
            val mergedProgress = AudioDownloadProgressPolicy.mergeLatestProgress(
                task.progress,
                matchingProgress
            )
            if (mergedProgress == task.progress) return@map task
            changed = true
            task.copy(progress = mergedProgress)
        }
        return if (changed) overlaidTasks else tasks
    }

    fun latestProgressForTask(
        task: DownloadTask,
        latestProgress: Map<String, DownloadProgress>
    ): DownloadProgress? {
        val songKey = task.song.stableKey()
        val candidates = latestProgress.values
            .asSequence()
            .filter { progress -> progress.songKey == songKey }
            .filter { progress ->
                progress.attemptId == null || progress.attemptId == task.attemptId
            }
            .toList()
        if (candidates.isEmpty()) return null

        val binding = progressCheckpoints.binding(songKey)
        binding?.let { owner ->
            candidates.firstOrNull { progress ->
                progress.operationId == owner.operationId &&
                    progress.attemptId == owner.attemptId
            }?.let { progress -> return progress }
        }
        task.progress?.operationId?.trim()
            ?.takeIf(String::isNotBlank)
            ?.let { operationId ->
                candidates.firstOrNull { progress ->
                    progress.operationId == operationId &&
                        progress.attemptId == task.attemptId
                }?.let { progress -> return progress }
            }
        val sameAttempt = candidates.filter { progress ->
            progress.attemptId == task.attemptId
        }
        return when {
            sameAttempt.size == 1 -> sameAttempt.single()
            sameAttempt.isEmpty() && candidates.size == 1 -> candidates.single()
            else -> null
        }
    }
}
