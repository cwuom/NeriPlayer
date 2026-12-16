package moe.ouom.neriplayer.core.download.manager.recovery

import moe.ouom.neriplayer.core.download.manager.facade.DownloadRecoveryCandidates
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.PendingDownloadQueueEntry
import moe.ouom.neriplayer.core.download.PendingResumableDownload
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.artifact.*
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchIdentity
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchRecoverySnapshot
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.IN_FLIGHT_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.ProgressEntry
import moe.ouom.neriplayer.core.download.execution.persistence.REUSABLE_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.core.download.execution.worker.PostCoreDownloadRecoveryWorker
import moe.ouom.neriplayer.core.download.manager.admission.*
import moe.ouom.neriplayer.core.download.manager.admission.isDownloadClearFenceActive
import moe.ouom.neriplayer.core.download.manager.batch.*
import moe.ouom.neriplayer.core.download.manager.batch.BatchMemberStallSettlement
import moe.ouom.neriplayer.core.download.manager.catalog.*
import moe.ouom.neriplayer.core.download.manager.commit.DownloadCommitArtifacts
import moe.ouom.neriplayer.core.download.manager.facade.*
import moe.ouom.neriplayer.core.download.manager.runtime.*
import moe.ouom.neriplayer.core.download.manager.runtime.POST_CORE_DOWNLOAD_OPERATION_STATES
import moe.ouom.neriplayer.core.download.manager.state.*
import moe.ouom.neriplayer.core.download.policy.*
import moe.ouom.neriplayer.core.download.policy.PendingWorkingProgressRecord
import moe.ouom.neriplayer.core.download.policy.PendingWorkingProgressSnapshot
import moe.ouom.neriplayer.core.download.policy.RecoveredDownloadTaskPresentation
import moe.ouom.neriplayer.core.download.policy.buildPendingWorkingProgressSnapshot
import moe.ouom.neriplayer.core.download.policy.recoveredDownloadTaskPresentation
import moe.ouom.neriplayer.core.download.policy.resolveRecoveredDownloadProgress
import moe.ouom.neriplayer.core.download.presentation.downloadProgressFraction
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.listPendingQueuedDownloads
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.*
import moe.ouom.neriplayer.core.player.download.network.DownloadNetworkRecoveryMonitor
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchState
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.BatchDownloadPresentationState
import moe.ouom.neriplayer.data.model.download.BatchDownloadTerminalState
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

internal const val RECOVERED_DURABLE_BATCH_PRESENTATION_ID_START = Long.MIN_VALUE + 1L

/** 进程重启后用固定 id 回填持久 operation，避免重复创建恢复横幅 */
internal const val RECOVERED_BATCH_DOWNLOAD_PRESENTATION_ID = Long.MIN_VALUE

internal fun normalizedPostCoreRecoveryOperationIds(
    operationIds: Collection<String>
): Set<String> {
    return operationIds
        .asSequence()
        .map(String::trim)
        .filter(String::isNotBlank)
        .toCollection(linkedSetOf())
}

private fun selectLatestPersistedDownloadProgress(entries: List<ProgressEntry>): List<ProgressEntry> {
    // 逐条保留每首歌的最新记录，避免 groupBy 在大曲库恢复时
    // 同时创建整批候选和临时映射
    val latestBySongKey = linkedMapOf<
        String,
        ProgressEntry
    >()
    entries.forEach { entry ->
        val songKey = entry.request.song.stableKey()
        if (songKey.isBlank()) return@forEach
        val previous = latestBySongKey[songKey]
        if (
            previous == null ||
                entry.updatedAtMs > previous.updatedAtMs ||
                (entry.updatedAtMs == previous.updatedAtMs &&
                    entry.request.operationId > previous.request.operationId)
        ) {
            latestBySongKey[songKey] = entry
        }
    }
    return latestBySongKey.values.sortedWith(
        compareBy<ProgressEntry> { it.queueOrder }
            .thenBy { it.request.operationId }
    )
}

private fun buildRestoredDownloadProgresses(
    restorableEntries: List<ProgressEntry>,
    presentationsByEntry: Map<ProgressEntry, RecoveredDownloadTaskPresentation>,
    effectiveAttemptIds: Map<String, Long>,
    pendingWorkingProgressSnapshot: PendingWorkingProgressSnapshot
): List<DownloadProgress> {
    return restorableEntries.mapNotNull { entry ->
        val request = entry.request
        val songKey = request.song.stableKey()
        val attemptId = request.attemptId?.takeIf { it > 0L }
            ?: effectiveAttemptIds[songKey]
            ?: return@mapNotNull null
        val restoredProgress = resolveRecoveredDownloadProgress(
            workingFileBytes = pendingWorkingProgressSnapshot.workingFileBytes(
                operationId = request.operationId,
                stableKey = songKey
            ),
            checkpointTotalBytes = entry.totalBytes,
            checkpointBytesWritten = entry.bytesWritten
        )
        val presentation = presentationsByEntry.getValue(entry)
        DownloadProgress(
            songKey = songKey,
            songId = request.song.id,
            fileName = request.song.name,
            bytesRead = restoredProgress?.bytesRead ?: 0L,
            totalBytes = restoredProgress?.totalBytes ?: 0L,
            speedBytesPerSec = 0L,
            stage = presentation.stage,
            attemptId = attemptId,
            operationId = request.operationId
        )
    }
}

internal class DownloadStartupStateRestore(
    private val admission: DownloadAdmission,
    private val batchMemberStallSettlement: BatchMemberStallSettlement,
    private val batchPresentation: DownloadBatchPresentation,
    private val batchPresentations: DownloadBatchPresentationRegistry,
    private val catalogPublication: DownloadCatalogPublication,
    private val commitArtifacts: DownloadCommitArtifacts,
    private val downloadAdmissionGate: DownloadAdmissionGate,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val progressCheckpoints: DownloadProgressCheckpointState,
    private val scope: CoroutineScope,
    private val startupRecoveryState: DownloadStartupRecoveryState,
    private val taskStore: DownloadTaskStore,
    private val audioCancellation: AudioDownloadCancellation,
    private val audioNetworkRecovery: DownloadNetworkRecoveryMonitor,
    private val downloadNetworkPolicy: DownloadNetworkPolicy,
    private val downloadPendingRecovery: DownloadPendingRecovery,
    private val downloadRecoveryCandidates: DownloadRecoveryCandidates
) {
    internal fun observeStorageStartupRecovery(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            ManagedDownloadStorage.collectStartupRecoveryResults collect@{ result ->
                if (!result.hasRecoveredEntries) {
                    return@collect
                }
                if (result.failedCount > 0) {
                    NPLogger.w(
                        TAG,
                        "后台下载启动清理存在未确认项，安排持久临时写入清理复查: " +
                            "failed=${result.failedCount}"
                    )
                    commitArtifacts.schedulePersistedTerminalTemporaryWriteCleanup(appContext)
                }
                NPLogger.d(
                    TAG,
                    "后台下载启动清理完成，安排目录对账: cleaned=${result.cleanedCount}, failed=${result.failedCount}"
                )
                catalogPublication.scheduleCatalogReconcile(appContext, forceRefresh = true)
            }
        }
    }

    internal suspend fun recoverPendingDownloadsForStartup(
        context: Context,
        admissionTicket: Long?
    ) {
        val appContext = context.applicationContext
        val capturedAdmissionTicket = admissionTicket ?: run {
            NPLogger.d(TAG, "清空期间跳过启动下载恢复")
            return
        }
        if (!admission.isDownloadAdmissionTicketCurrent(appContext, capturedAdmissionTicket)) {
            NPLogger.d(TAG, "启动下载恢复票据已失效，跳过旧恢复请求")
            return
        }
        startupRecoveryState.withPendingDownloadRecoverySlot("startup") {
            if (!admission.isDownloadAdmissionTicketCurrent(appContext, capturedAdmissionTicket)) {
                NPLogger.d(TAG, "跳过启动下载恢复: 清空栅栏仍在生效")
                return@withPendingDownloadRecoverySlot
            }
            admission.promoteWaitingStorageMutationsForRecovery(
                context = appContext,
                admissionTicket = capturedAdmissionTicket
            )
            if (!downloadRecoveryCandidates.hasPendingRecoveryCandidatesImpl(appContext)) {
                return@withPendingDownloadRecoverySlot
            }
            reconcilePendingDownloadArtifacts(
                context = appContext,
                admissionTicket = capturedAdmissionTicket
            )
            if (!admission.isDownloadAdmissionTicketCurrent(appContext, capturedAdmissionTicket)) {
                return@withPendingDownloadRecoverySlot
            }
            batchPresentation.waitForActiveDownloadJobsToSettle()
            batchPresentation.waitForQueuedTasksToAttachToBatch()
            if (batchPresentation.hasBlockingActiveDownloadOperationsForRecovery()) {
                NPLogger.d(TAG, "延后启动下载恢复: 当前已有活动下载")
                return@withPendingDownloadRecoverySlot
            }
            val deferredSongKeys = downloadNetworkPolicy.deferPendingDownloadRecoveryForNetworkPolicyIfNeeded(
                context = appContext,
                reason = "startup",
                admissionTicket = capturedAdmissionTicket
            )
            downloadPendingRecovery.recoverPendingResumableDownloads(
                context = appContext,
                reason = "startup",
                excludedSongKeys = deferredSongKeys,
                admissionTicket = capturedAdmissionTicket
            )
            // startBatchDownload 已登记活动任务，只需让调度协程先运行一次
            yield()
        }
    }

    internal fun loadPendingWorkingProgressSnapshotOnce(
        context: Context
    ): PendingWorkingProgressSnapshot {
        return progressCheckpoints.loadPendingWorkingProgressSnapshotOnce {
            try {
                ManagedDownloadStorage.listPendingResumableDownloads(context)
                    .map { pending ->
                        val bytesWritten = runCatching {
                            if (pending.workingFile.isFile) {
                                pending.workingFile.length()
                            } else {
                                0L
                            }
                        }.getOrDefault(0L)
                        PendingWorkingProgressRecord(
                            operationId = pending.operationId,
                            stableKey = pending.song.stableKey(),
                            bytesWritten = bytesWritten
                        )
                    }
                    .let(::buildPendingWorkingProgressSnapshot)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                NPLogger.w(
                    TAG,
                    "读取工作文件进度快照失败，回退到 Room 检查点: ${error.message}",
                    error
                )
                // SAF 或 staging 短暂不可见时不能把空快照永久标记为已加载
                // 后续宿主恢复会再次尝试，避免重启后进度卡在 Room 的 0
                NPLogger.d(TAG, "工作文件快照未完成，保留未加载状态等待重试")
                null
            }
        }
    }

    /** 修正旧版本把 core 已落盘误记为批次完成的持久快照 */
    internal suspend fun repairPersistedPostCoreBatchCompletions(
        context: Context,
        admissionTicket: Long?
    ) {
        val capturedAdmissionTicket = admissionTicket ?: return
        if (!admission.isDownloadAdmissionTicketCurrent(context, capturedAdmissionTicket)) return
        val postCoreOperationIds = try {
            normalizedPostCoreRecoveryOperationIds(
                DownloadExecutionRoomStore.listByStatesAnyLibrary(
                    context = context,
                    states = POST_CORE_DOWNLOAD_OPERATION_STATES
                ).map { entry -> entry.request.operationId }
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            NPLogger.w(TAG, "读取历史批次误计数候选失败，保留原快照: ${error.message}", error)
            return
        }
        if (postCoreOperationIds.isEmpty()) return
        PostCoreDownloadRecoveryWorker.cancelLegacyPerOperationWork(
            context = context,
            operationIds = postCoreOperationIds
        )
        if (!admission.isDownloadAdmissionTicketCurrent(context, capturedAdmissionTicket)) return
        val repairedCount = try {
            DownloadExecutionRoomStore.repairPrematurePostCoreBatchCompletions(
                context = context,
                operationIds = postCoreOperationIds
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            NPLogger.w(TAG, "修复历史批次误计数失败，保留原完成数量: ${error.message}", error)
            return
        }
        if (repairedCount > 0) {
            NPLogger.i(TAG, "已撤销历史批次中过早写入的完成标记: count=$repairedCount")
        }
    }

    internal suspend fun restorePersistedBatchDownloadPresentations(context: Context) {
        batchMemberStallSettlement.settleBeforeRestore(context)
        val snapshots = try {
            DownloadExecutionRoomStore.readOpenBatchSnapshots(context)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "启动恢复持久下载批次失败，保留 operation 恢复路径: ${error.message}",
                error
            )
            return
        }
        val networkIsWifi = context.applicationContext.currentDownloadNetworkTypeOrNull() ==
            TrafficNetworkType.WIFI
        if (networkIsWifi) {
            runCatching {
                val networkGeneration = audioNetworkRecovery.currentDownloadNetworkGeneration()
                DownloadExecutionRoomStore.clearAllOpenBatchNetworkPolicyFences(
                    context = context.applicationContext,
                    networkGeneration = networkGeneration
                )
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "启动时清除已恢复 WIFI 的批次网络等待状态失败: ${error.message}",
                    error
                )
            }
        }
        val consistentSnapshots = snapshots.filter(
            DownloadBatchRecoverySnapshot::isConsistent
        )
        if (consistentSnapshots.isEmpty()) {
            if (snapshots.isNotEmpty()) {
                NPLogger.w(TAG, "启动批次快照不完整，跳过展示恢复并保留 operation 调度")
            }
            return
        }
        val recovered = linkedMapOf<Long, BatchDownloadPresentationState>()
        consistentSnapshots.forEachIndexed { index, snapshot ->
            val presentationId = RECOVERED_DURABLE_BATCH_PRESENTATION_ID_START + index
            val memberAttemptIds = snapshot.members.associate { member ->
                member.stableKey to member.attemptId?.takeIf { it > 0L }
            }
            val memberOperationIds = snapshot.members.mapNotNull { member ->
                member.operationId?.takeIf(String::isNotBlank)
                    ?.let { operationId -> member.stableKey to operationId }
            }.toMap()
            if (memberAttemptIds.isEmpty()) return@forEachIndexed
            if (!networkIsWifi && snapshot.batch.stateBits and DownloadBatchState.NETWORK_WAIT != 0) {
                audioCancellation.pauseDownloadsForNetworkPolicy(
                    snapshot.members.map { member -> member.stableKey }
                )
            }
            val terminalStates = snapshot.members.mapNotNull { member ->
                val terminalState = when (member.terminalBits) {
                    1 -> BatchDownloadTerminalState.COMPLETED
                    2 -> BatchDownloadTerminalState.FAILED
                    4 -> BatchDownloadTerminalState.CANCELLED
                    else -> null
                }
                terminalState?.let { state -> member.stableKey to state }
            }.toMap()
            val maximumObservedFractions = snapshot.members.mapNotNull { member ->
                member.maxFractionMilli.coerceIn(0, 1_000)
                    .takeIf { fraction -> fraction > 0 }
                    ?.let { fraction -> member.stableKey to fraction / 1_000f }
            }.toMap()
            val initiallyCompletedSongKeys = snapshot.members
                .filter { member -> member.initiallyCompleted }
                .mapTo(linkedSetOf()) { member -> member.stableKey }
            batchPresentations.bindDurableIdentity(
                presentationId,
                DownloadBatchIdentity(
                    batchId = snapshot.batch.batchId,
                    generation = snapshot.batch.generation
                )
            )
            recovered[presentationId] = BatchDownloadPresentationState(
                id = presentationId,
                memberAttemptIds = memberAttemptIds,
                memberOperationIds = memberOperationIds,
                terminalStates = terminalStates,
                maximumObservedFractions = maximumObservedFractions,
                initiallyCompletedSongKeys = initiallyCompletedSongKeys,
                batchId = snapshot.batch.batchId,
                batchGeneration = snapshot.batch.generation
            )
        }
        if (recovered.isNotEmpty()) {
            batchPresentations.update { presentations ->
                presentations + recovered
            }
            NPLogger.d(
                TAG,
                "启动恢复持久下载批次: batches=${recovered.size}, " +
                    "members=${recovered.values.sumOf { presentation -> presentation.memberAttemptIds.size }}"
            )
        }
    }

    internal suspend fun restorePersistedDownloadProgress(
        context: Context,
        admissionTicket: Long?
    ) {
        try {
            val capturedAdmissionTicket = admissionTicket ?: run {
                NPLogger.d(TAG, "清空期间跳过启动下载进度回填")
                return
            }
            if (!admission.isDownloadAdmissionTicketCurrent(context, capturedAdmissionTicket)) {
                NPLogger.d(TAG, "启动下载进度回填票据已失效，跳过旧恢复请求")
                return
            }
            val entries = runCatching {
                DownloadExecutionRoomStore.listProgressEntriesAnyLibrary(context)
            }.getOrElse { error ->
                NPLogger.w(
                    TAG,
                    "启动恢复下载进度失败，保留 Room 状态等待后续恢复: ${error.message}",
                    error
                )
                return
            }
            if (entries.isEmpty()) return
            val latestEntries = selectLatestPersistedDownloadProgress(entries)
            if (latestEntries.isEmpty()) return
            val pendingWorkingProgressSnapshot =
                loadPendingWorkingProgressSnapshotOnce(context)
            val nowMs = System.currentTimeMillis()
            val presentationsByEntry = latestEntries.mapNotNull { entry ->
                recoveredDownloadTaskPresentation(
                    operationState = entry.state,
                    stopRequestedByUser = entry.stopRequestedByUser,
                    batchStateBits = entry.batchStateBits,
                    nextRetryAtMs = entry.nextRetryAtMs,
                    lastErrorCode = entry.lastErrorCode,
                    nowMs = nowMs
                )?.let { presentation -> entry to presentation }
            }.toMap()
            val restorableEntries = presentationsByEntry.keys.toList()
            val durableAttemptIds = restorableEntries.mapNotNull { entry ->
                entry.request.attemptId?.takeIf { it > 0L }?.let { attemptId ->
                    entry.request.song.stableKey() to attemptId
                }
            }.toMap()
            var restoredCount = 0
            var blockedByDurableClear = false
            val admitted = downloadAdmissionGate.admit(capturedAdmissionTicket) admission@{
                if (isDownloadClearFenceActive(context)) {
                    blockedByDurableClear = true
                    return@admission
                }
                // 按队号一次恢复混合状态，不能按状态分组重新排列卡片
                val effectiveAttemptIds = taskStore.ensureDownloadTasks(
                    songs = restorableEntries.map { it.request.song },
                    durableAttemptIds = durableAttemptIds,
                    statusesBySongKey = restorableEntries.associate {
                        it.request.song.stableKey() to presentationsByEntry.getValue(it).status
                    },
                    failureReasonsBySongKey = restorableEntries.mapNotNull { entry ->
                        presentationsByEntry.getValue(entry).failureReason?.let { reason ->
                            entry.request.song.stableKey() to reason
                        }
                    }.toMap()
                )
                restorableEntries.forEach { entry ->
                    if (entry.request.attemptId == null) {
                        val attemptId = effectiveAttemptIds[entry.request.song.stableKey()]
                        if (attemptId != null) {
                            runCatching {
                                DownloadExecutionRoomStore.ensureAttemptId(
                                    context = context,
                                    operationId = entry.request.operationId,
                                    stableKey = entry.request.song.stableKey(),
                                    attemptId = attemptId
                                )
                            }.onFailure { error ->
                                NPLogger.w(
                                    TAG,
                                    "补写旧下载 operation attemptId 失败，保留本次卡片恢复: " +
                                        "operationId=${entry.request.operationId}, " +
                                        "error=${error.message}",
                                    error
                                )
                            }
                        }
                    }
                }
                val restoredProgresses = buildRestoredDownloadProgresses(
                    restorableEntries, presentationsByEntry, effectiveAttemptIds, pendingWorkingProgressSnapshot
                )
                restoredCount = taskStore.restoreProgressBatch(restoredProgresses)
                restoreProgressBatchPresentation(
                    restorableEntries, presentationsByEntry, effectiveAttemptIds, restoredProgresses
                )
            }
            if (!admitted || blockedByDurableClear) {
                NPLogger.i(
                    TAG,
                    "下载清空已使启动进度快照过期，跳过任务卡片回填: " +
                        "operations=${latestEntries.size}"
                )
                return
            }
            NPLogger.d(
                TAG,
                "启动恢复下载进度任务卡片: operations=${latestEntries.size}, " +
                    "restored=$restoredCount, explicitResume=${latestEntries.size - restorableEntries.size}, " +
                    "withRoomBytes=${restorableEntries.count { it.bytesWritten > 0L }}, " +
                    "withWorkingBytes=${restorableEntries.count { entry ->
                        pendingWorkingProgressSnapshot.workingFileBytes(
                            operationId = entry.request.operationId,
                            stableKey = entry.request.song.stableKey()
                        ) > 0L
                    }}"
            )
        } finally {
            startupRecoveryState.markStartupProgressRestoreReady()
        }
    }

    internal suspend fun reconcilePendingDownloadArtifacts(
        context: Context,
        admissionTicket: Long? = downloadAdmissionGate.openTicketOrNull()
    ) {
        if (
            admissionTicket != null &&
                !admission.isDownloadAdmissionTicketCurrent(context, admissionTicket)
        ) {
            return
        }
        val durableSongs = try {
            DownloadExecutionRoomStore.listByStatesAnyLibrary(
                context = context,
                states = REUSABLE_OPERATION_STATES +
                    IN_FLIGHT_OPERATION_STATES +
                    listOf(WAITING_STORAGE_MUTATION_OPERATION_STATE),
                excludeUserStoppedOperations = true
            ).map { entry -> entry.request.song }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "读取持久下载 artifact 对账候选失败: ${error.message}",
                error
            )
            emptyList()
        }
        val songs = buildList {
            addAll(
                listPendingQueuedDownloads(context)
                    .map(PendingDownloadQueueEntry::song)
            )
            addAll(
                ManagedDownloadStorage.listPendingResumableDownloads(context)
                    .map(PendingResumableDownload::song)
            )
            addAll(durableSongs)
            addAll(downloadNetworkPolicy.currentWaitingNetworkTaskSongs())
        }.distinctBy(SongItem::stableKey)
        if (songs.isEmpty()) return
        if (
            admissionTicket != null &&
                !admission.isDownloadAdmissionTicketCurrent(context, admissionTicket)
        ) {
            return
        }
        runCatching {
            admission.admitArtifactRecoveryMutation(
                context = context,
                admissionTicket = admissionTicket
            ) {
                managedDownloadArtifactCoordinator.reconcilePendingStorage(
                    context = context,
                    songs = songs
                )
            }
        }.onFailure { error ->
            NPLogger.w(TAG, "启动恢复前对账 pending artifact 失败: ${error.message}", error)
        }
    }

    private fun restoreProgressBatchPresentation(
        restorableEntries: List<ProgressEntry>,
        presentationsByEntry: Map<ProgressEntry, RecoveredDownloadTaskPresentation>,
        effectiveAttemptIds: Map<String, Long>,
        restoredProgresses: List<DownloadProgress>
    ) {
        val recoveredMemberAttemptIds = restorableEntries.filterNot {
            presentationsByEntry.getValue(it).status == DownloadStatus.FAILED
        }.associate { entry ->
            val songKey = entry.request.song.stableKey()
            songKey to (
                entry.request.attemptId?.takeIf { attemptId -> attemptId > 0L }
                    ?: effectiveAttemptIds[songKey]
                )
        }
        val recoveredMaximumObservedFractions = restoredProgresses
            .associate { progress ->
                progress.songKey to downloadProgressFraction(progress)
            }
            .filterValues { fraction -> fraction > 0f }
        batchPresentations.update { presentations ->
            if (recoveredMemberAttemptIds.isEmpty()) {
                presentations - RECOVERED_BATCH_DOWNLOAD_PRESENTATION_ID
            } else {
                var matchedDurablePresentation = false
                val updatedPresentations = presentations.mapValues { (_, presentation) ->
                    val matchingKeys = recoveredMemberAttemptIds.keys
                        .filter { songKey -> songKey in presentation.memberAttemptIds }
                    if (matchingKeys.isEmpty()) {
                        presentation
                    } else {
                        matchedDurablePresentation = true
                        presentation.copy(
                            memberAttemptIds = presentation.memberAttemptIds.mapValues { (songKey, currentAttemptId) ->
                                recoveredMemberAttemptIds[songKey] ?: currentAttemptId
                            },
                            maximumObservedFractions = presentation.maximumObservedFractions
                                .toMutableMap()
                                .apply {
                                    matchingKeys.forEach { songKey ->
                                        val incoming = recoveredMaximumObservedFractions[songKey]
                                            ?: return@forEach
                                        this[songKey] = maxOf(this[songKey] ?: 0f, incoming)
                                    }
                                }
                        )
                    }
                }
                if (matchedDurablePresentation) {
                    updatedPresentations - RECOVERED_BATCH_DOWNLOAD_PRESENTATION_ID
                } else {
                    updatedPresentations + (
                        RECOVERED_BATCH_DOWNLOAD_PRESENTATION_ID to
                            BatchDownloadPresentationState(
                                id = RECOVERED_BATCH_DOWNLOAD_PRESENTATION_ID,
                                memberAttemptIds = recoveredMemberAttemptIds,
                                maximumObservedFractions = recoveredMaximumObservedFractions
                            )
                    )
                }
            }
        }
    }
}
