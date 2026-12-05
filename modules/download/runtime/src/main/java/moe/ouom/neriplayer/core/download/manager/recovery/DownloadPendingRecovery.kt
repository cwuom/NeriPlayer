package moe.ouom.neriplayer.core.download.manager.recovery

import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import android.content.Context
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.PendingDownloadQueueEntry
import moe.ouom.neriplayer.core.download.PendingDownloadRecoveryDirectSettlement
import moe.ouom.neriplayer.core.download.PendingDownloadRecoveryPlan
import moe.ouom.neriplayer.core.download.RecoveryDirectSettlementResult
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.DIRECT_CACHED_COMPLETION_SOURCE_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.IN_FLIGHT_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.REUSABLE_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.StateEntry
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.batch.recovery.DownloadBatchFinalizationLookup
import moe.ouom.neriplayer.core.download.manager.batch.recovery.DownloadBatchHostScheduling
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchPresentation
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchStartup
import moe.ouom.neriplayer.core.download.manager.batch.request.DownloadBatchRequests
import moe.ouom.neriplayer.core.download.manager.batch.request.purgeSettledRecoveryEntries
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.runtime.shouldSkipDownload
import moe.ouom.neriplayer.core.download.manager.state.DownloadStartupRecoveryState
import moe.ouom.neriplayer.core.download.policy.PendingDownloadRecoveryCandidate
import moe.ouom.neriplayer.core.download.policy.durableOperationRecoveryPriority
import moe.ouom.neriplayer.core.download.policy.mergePendingDownloadRecoveryCandidates
import moe.ouom.neriplayer.core.download.policy.recoveryOperationIdsForKeys
import moe.ouom.neriplayer.core.download.policy.shouldRecoverDownloadCandidateWithBatch
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.deleteWorkingDownloadArtifacts
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.listPendingQueuedDownloads
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stableKey

private suspend fun readDurableRecoveryEntriesBySong(context: Context): Map<String, StateEntry> {
    val durableOperationEntries = if (
        ManagedDownloadDirectoryMutationFence.isActive(context)
    ) {
        emptyList()
    } else try {
        // 这里只读已经绑定到当前目录的 operation，重绑定必须由上层准入区完成
        DownloadExecutionRoomStore.listByStates(
            context = context,
            states = REUSABLE_OPERATION_STATES +
                IN_FLIGHT_OPERATION_STATES +
                listOf(WAITING_STORAGE_MUTATION_OPERATION_STATE),
            excludeUserStoppedOperations = true
        )
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        NPLogger.w(
            TAG,
            "读取持久下载 operation 失败，保留文件队列等待重试: ${error.message}",
            error
        )
        emptyList()
    }
    return durableOperationEntries
        .groupBy { entry -> entry.request.song.stableKey() }
        .mapNotNull { (songKey, entries) ->
            entries.maxWithOrNull(
                compareBy<StateEntry> { it.updatedAtMs }
                    .thenBy { durableOperationRecoveryPriority(it.state) }
                    .thenBy { it.request.operationId }
            )?.let { entry -> songKey to entry }
        }
        .toMap()
}

private data class ClassifiedDownloadRecoveryCandidates(
    val resumableSongs: List<SongItem>,
    val settledSongKeys: Set<String>,
    val settledOperationIds: Set<String>,
    val workingFilesToDelete: List<File>,
    val directSettlements: List<PendingDownloadRecoveryDirectSettlement>,
    val explicitResumeKeys: Set<String>
)

internal class DownloadPendingRecovery(
    private val admission: DownloadAdmission,
    private val batchPresentation: DownloadBatchPresentation,
    private val batchRequests: DownloadBatchRequests,
    private val downloadAdmissionGate: DownloadAdmissionGate,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val scheduling: DownloadScheduling,
    private val startupRecoveryState: DownloadStartupRecoveryState,
    private val taskStore: DownloadTaskStore,
    private val downloadBatchHostScheduling: DownloadBatchHostScheduling,
    private val downloadBatchStartup: DownloadBatchStartup,
    private val downloadBatchFinalizationLookup: DownloadBatchFinalizationLookup
) {
    internal suspend fun recoverPendingResumableDownloads(
        context: Context,
        reason: String,
        excludedSongKeys: Set<String> = emptySet(),
        admissionTicket: Long? = downloadAdmissionGate.openTicketOrNull()
    ): Boolean {
        val capturedAdmissionTicket = admissionTicket ?: run {
            NPLogger.d(TAG, "清空期间跳过未完成下载恢复: reason=$reason")
            return false
        }
        if (!admission.isDownloadAdmissionTicketCurrent(context, capturedAdmissionTicket)) {
            NPLogger.d(TAG, "跳过未完成下载恢复: 清空栅栏仍在生效, reason=$reason")
            return false
        }
        if (ManagedDownloadDirectoryMutationFence.isActive(context)) {
            NPLogger.d(TAG, "跳过未完成下载恢复: 目录迁移栅栏仍在生效, reason=$reason")
            return false
        }
        return startupRecoveryState.pendingDownloadRecoveryMutex.withLock {
            recoverPendingResumableDownloadsLocked(
                context = context,
                reason = reason,
                excludedSongKeys = excludedSongKeys,
                admissionTicket = capturedAdmissionTicket
            )
        }
    }

    internal suspend fun recoverPendingResumableDownloadsLocked(
        context: Context,
        reason: String,
        excludedSongKeys: Set<String>,
        admissionTicket: Long
    ): Boolean {
        return try {
            val recoveryPlan = prepareResumableRecoveryPlan(context, reason, admissionTicket) ?: return false

            if (!admission.isDownloadAdmissionTicketCurrent(context, admissionTicket)) {
                return false
            }
            var directSettlementResult = RecoveryDirectSettlementResult(
                settledSongKeys = emptySet(),
                settledOperationIds = emptySet(),
                failedSongKeys = emptySet()
            )
            val settledEntriesPurged = admission.admitDownloadMutation(context, admissionTicket) {
                directSettlementResult = batchRequests.settlePendingDownloadRecoveryDirectHits(
                    context = context,
                    settlements = recoveryPlan.directSettlements
                )
                recoveryPlan.workingFilesToDelete.forEach(
                    ::deleteWorkingDownloadArtifacts
                )
                purgeSettledRecoveryEntries(
                    context,
                    recoveryPlan.settledOperationIds + directSettlementResult.settledOperationIds,
                    recoveryPlan.settledSongKeys + directSettlementResult.settledSongKeys
                )
            }
            if (!settledEntriesPurged) {
                return false
            }

            val resumableSongs = recoveryPlan.resumableSongs.filterNot { song ->
                song.stableKey() in excludedSongKeys ||
                    song.stableKey() in directSettlementResult.settledSongKeys
            }
            if (resumableSongs.isEmpty()) {
                return false
            }

            val antiJoinedResumableSongs =
                (
                    managedDownloadArtifactCoordinator.filterNotFinalized(
                        context = context,
                        songs = resumableSongs
                    ) + resumableSongs.filter { song ->
                        song.stableKey() in directSettlementResult.failedSongKeys
                    }
                ).distinctBy(SongItem::stableKey)
            val antiJoinedResumableKeys = antiJoinedResumableSongs.mapTo(HashSet(), SongItem::stableKey)
            val finalizedRecoveryKeys = resumableSongs
                .asSequence()
                .map(SongItem::stableKey)
                .filterNot { key -> key in directSettlementResult.failedSongKeys }
                .filterNot { key -> key in antiJoinedResumableKeys }
                .toSet()
            if (finalizedRecoveryKeys.isNotEmpty()) {
                if (!admission.isDownloadAdmissionTicketCurrent(context, admissionTicket)) {
                    return false
                }
                val finalizedEntriesPurged = admission.admitDownloadMutation(context, admissionTicket) {
                    purgeSettledRecoveryEntries(
                        context,
                        recoveryOperationIdsForKeys(
                            candidates = recoveryPlan.recoveryCandidates,
                            songKeys = finalizedRecoveryKeys
                        ),
                        finalizedRecoveryKeys
                    )
                }
                if (!finalizedEntriesPurged) {
                    return false
                }
            }

            NPLogger.d(
                TAG,
                "检测到未完成下载，准备自动恢复: reason=$reason, " +
                    "count=${antiJoinedResumableSongs.size}, " +
                    "deferred=${excludedSongKeys.size}, " +
                    "antiJoinedFinalized=${finalizedRecoveryKeys.size}, " +
                    "explicitResume=${recoveryPlan.explicitResumeKeys.size}, " +
                    "queued=${recoveryPlan.pendingQueuedDownloads.size}, " +
                    "partial=${recoveryPlan.pendingDownloads.size}"
            )
            if (antiJoinedResumableSongs.isEmpty()) {
                return false
            }
            if (!admission.isDownloadAdmissionTicketCurrent(context, admissionTicket)) {
                NPLogger.d(TAG, "清空使未完成下载恢复请求过期: reason=$reason")
                return false
            }
            scheduleResumableRecovery(
                context, recoveryPlan, antiJoinedResumableSongs, directSettlementResult, admissionTicket
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            NPLogger.e(TAG, "自动恢复未完成下载失败: ${error.message}", error)
            false
        }
    }

    internal suspend fun resolvePendingDownloadRecoveryPlan(
        context: Context
    ): PendingDownloadRecoveryPlan {
        val pendingQueuedDownloads = listPendingQueuedDownloads(context)
        val pendingDownloads = ManagedDownloadStorage.listPendingResumableDownloads(context)
        val durableOperationEntryBySongKey = readDurableRecoveryEntriesBySong(context)
        val durableOperationBySongKey = durableOperationEntryBySongKey
            .mapValues { (_, entry) -> entry.request }
        // Room 的 queue_order 是用户提交顺序的持久副本。恢复时保留它，
        // 不能按 UUID 排序，否则重启后会改变下载顺序
        val durableQueueDownloads = durableOperationEntryBySongKey.values
            .sortedWith(
                compareBy<StateEntry> { it.queueOrder }
                    .thenBy { it.createdAtMs }
                    .thenBy { it.request.operationId }
            )
            .mapIndexed { index, entry ->
                val request = entry.request
                PendingDownloadQueueEntry(
                    stableKey = request.song.stableKey(),
                    song = request.song,
                    order = pendingQueuedDownloads.size + index,
                    queuedAtMs = 0L,
                    operationId = request.operationId,
                    requiresWifiNetwork = request.requiresWifiNetwork
                )
            }
        val durableInFlightRequests = durableOperationEntryBySongKey.values
            .asSequence()
            .filter { entry -> entry.state in IN_FLIGHT_OPERATION_STATES }
            .map { entry -> entry.request }
            .toList()
        val cancelledOperationEntries = DownloadExecutionRoomStore.listByStatesAnyLibrary(
            context = context,
            states = listOf("CANCEL_REQUESTED", "CANCELLED")
        )
        val cancelledDownloadKeys = cancelledOperationEntries
            .mapTo(linkedSetOf()) { entry -> entry.request.song.stableKey() }
        val cancelledOperationIds = cancelledOperationEntries
            .mapTo(linkedSetOf()) { entry -> entry.request.operationId }
        val externallyStoppedSongKeys = DownloadExecutionHosts.default
            .externallyStoppedSongKeys(context)
        val durableNetworkPoliciesBySongKey = durableOperationEntryBySongKey.values
            .sortedWith(
                compareBy<StateEntry> { it.updatedAtMs }
                    .thenBy { durableOperationRecoveryPriority(it.state) }
                    .thenBy { it.request.operationId }
            )
            .associate { entry ->
                entry.request.song.stableKey() to entry.request.requiresWifiNetwork
            }
        val recoveryCandidates = mergePendingDownloadRecoveryCandidates(
            queuedDownloads = pendingQueuedDownloads + durableQueueDownloads,
            resumableDownloads = pendingDownloads,
            cancelledKeys = cancelledDownloadKeys,
            cancelledOperationIds = cancelledOperationIds
        ).map { candidate ->
            val durableRequest = durableOperationBySongKey[candidate.song.stableKey()]
            candidate.copy(
                operationId = durableRequest?.operationId ?: candidate.operationId,
                requiresWifiNetwork = durableNetworkPoliciesBySongKey[
                    candidate.song.stableKey()
                ] ?: candidate.requiresWifiNetwork
            )
        }
        // 固定每个候选在本次恢复计划中的 operation 身份，后续清理只能触碰这批身份
        // 不能因同一 stable key 的替代请求而误删新队列
        val resolvedRecoveryCandidates = recoveryCandidates.map { candidate ->
            if (candidate.operationId != null) {
                candidate
            } else {
                candidate.copy(
                    operationId = DownloadExecutionHosts.default.operationIdForSong(
                        context,
                        candidate.song.stableKey()
                    )
                )
            }
        }
        val recoveryCandidateKeys = resolvedRecoveryCandidates
            .mapTo(mutableSetOf()) { candidate -> candidate.song.stableKey() }
            .apply { addAll(externallyStoppedSongKeys) }
        val classified = classifyDownloadRecoveryCandidates(
            context, resolvedRecoveryCandidates, durableOperationEntryBySongKey, externallyStoppedSongKeys
        )
        return PendingDownloadRecoveryPlan(
            pendingQueuedDownloads = pendingQueuedDownloads,
            pendingDownloads = pendingDownloads,
            recoveryCandidates = resolvedRecoveryCandidates,
            recoveryCandidateKeys = recoveryCandidateKeys,
            resumableSongs = classified.resumableSongs,
            directSettlements = classified.directSettlements,
            settledSongKeys = classified.settledSongKeys,
            settledOperationIds = classified.settledOperationIds,
            workingFilesToDelete = classified.workingFilesToDelete,
            explicitResumeKeys = classified.explicitResumeKeys,
            durableInFlightRequests = durableInFlightRequests
        )
    }

    private suspend fun prepareResumableRecoveryPlan(context: Context, reason: String, admissionTicket: Long): PendingDownloadRecoveryPlan? {
        val rehomeAdmitted = admission.admitDownloadMutation(context, admissionTicket) {
            DownloadExecutionRoomStore.rehomeActiveOperationsToCurrentLibrary(context)
        }
        if (!rehomeAdmitted) {
            NPLogger.d(TAG, "清空使未完成下载恢复重绑定过期: reason=$reason")
            return null
        }
        admission.promoteWaitingStorageMutationsForRecovery(context, admissionTicket)
        val recoveryPlan = resolvePendingDownloadRecoveryPlan(context)
        if (!admission.isDownloadAdmissionTicketCurrent(context, admissionTicket)) {
            NPLogger.d(TAG, "清空使未完成下载恢复计划过期: reason=$reason")
            return null
        }
        val obsoleteTasksRemoved = admission.admitDownloadMutation(context, admissionTicket) {
            taskStore.removeObsoleteWaitingNetworkTasks(recoveryPlan.recoveryCandidateKeys)
        }
        if (!obsoleteTasksRemoved) {
            return null
        }
        if (recoveryPlan.recoveryCandidates.isEmpty()) {
            if (recoveryPlan.pendingQueuedDownloads.isEmpty() && recoveryPlan.pendingDownloads.isEmpty()) {
                val cancelledPurged = admission.admitDownloadMutation(context, admissionTicket) {
                    DownloadExecutionRoomStore.purgeAllCancelled(context)
                }
                if (!cancelledPurged) {
                    return null
                }
            }
            return null
        }
        return recoveryPlan
    }

    private suspend fun scheduleResumableRecovery(
        context: Context,
        recoveryPlan: PendingDownloadRecoveryPlan,
        antiJoinedResumableSongs: List<SongItem>,
        directSettlementResult: RecoveryDirectSettlementResult,
        admissionTicket: Long
    ): Boolean {
        // Room operation 是持久队列的唯一调度入口。只有带物理 partial 文件的
        // 歌曲需要批量恢复以保留 staging，其余任务直接交给共享泵，避免重启时
        // 为几百个已经落盘的 operation 再创建一轮批量协程
        val antiJoinedKeys = antiJoinedResumableSongs
            .mapTo(linkedSetOf(), SongItem::stableKey)
        val partialRecoverySongs = recoveryPlan.recoveryCandidates
            .asSequence()
            .filter { candidate ->
                shouldRecoverDownloadCandidateWithBatch(
                    songKey = candidate.song.stableKey(),
                    antiJoinedKeys = antiJoinedKeys,
                    hasWorkingFile = candidate.workingFile != null
                )
            }
            .sortedBy(PendingDownloadRecoveryCandidate::order)
            .map(PendingDownloadRecoveryCandidate::song)
            .distinctBy(SongItem::stableKey)
            .toList()
        val partialRecoveryKeys = partialRecoverySongs.mapTo(
            linkedSetOf(),
            SongItem::stableKey
        )
        val queuedOnlySongs = antiJoinedResumableSongs.filterNot { song ->
            song.stableKey() in partialRecoveryKeys
        }
        val queuedOnlyKeys = queuedOnlySongs.mapTo(
            linkedSetOf(),
            SongItem::stableKey
        )
        val directSettlementKeys = directSettlementResult.settledSongKeys
        val inFlightRequests = recoveryPlan.durableInFlightRequests.filter { request ->
            request.song.stableKey() in queuedOnlyKeys &&
                request.song.stableKey() !in directSettlementKeys
        }
        val partialRecoveryStarted = if (partialRecoverySongs.isEmpty()) {
            false
        } else {
            downloadBatchStartup.startBatchDownload(
                context = context,
                songs = partialRecoverySongs,
                skipTrafficRiskPrompt = true,
                cleanupBeforeStart = false,
                deferForNetworkPolicy = true,
                userInitiated = false,
                requestedAdmissionTicket = admissionTicket,
                awaitAdmissionWhenUnavailable = false
            ) != null
        }
        downloadBatchHostScheduling.recoverInFlightDownloadOperations(
            context = context,
            requests = inFlightRequests,
            admissionTicket = admissionTicket
        )
        val pumpNeeded = queuedOnlySongs.isNotEmpty() || inFlightRequests.isNotEmpty()
        val pumpScheduled = if (pumpNeeded) {
            scheduling.wakeDownloadExecutionPump(
                context = context,
                reason = "persisted_recovery"
            )
        } else {
            false
        }
        if (partialRecoveryStarted || pumpScheduled || pumpNeeded) {
            NPLogger.i(
                TAG,
                "持久下载恢复已分流到共享泵: " +
                    "queued=${queuedOnlySongs.size}, " +
                    "partial=${partialRecoverySongs.size}, " +
                    "inFlight=${inFlightRequests.size}, pump=${pumpScheduled}"
            )
            return true
        }
        return false
    }

    private suspend fun classifyDownloadRecoveryCandidates(
        context: Context,
        resolvedRecoveryCandidates: List<PendingDownloadRecoveryCandidate>,
        durableOperationEntryBySongKey: Map<String, StateEntry>,
        externallyStoppedSongKeys: Set<String>
    ): ClassifiedDownloadRecoveryCandidates {
        val resumableSongs = mutableListOf<SongItem>()
        val settledSongKeys = mutableSetOf<String>()
        val settledOperationIds = mutableSetOf<String>()
        val workingFilesToDelete = mutableListOf<File>()
        val directSettlements = mutableListOf<PendingDownloadRecoveryDirectSettlement>()
        val explicitResumeKeys = mutableSetOf<String>()
        val batchCompletionCatalogIndex = downloadBatchFinalizationLookup.loadBatchCompletionCatalogIndex(context)
        val fastCompletedSongKeys = batchPresentation.findFastCompletedBatchSongKeys(
            context = context,
            songs = resolvedRecoveryCandidates.map(PendingDownloadRecoveryCandidate::song),
            catalogIndex = batchCompletionCatalogIndex
        )
        resolvedRecoveryCandidates.forEach { candidate ->
            val song = candidate.song
            val songKey = song.stableKey()
            val operationId = candidate.operationId
            val durableEntry = durableOperationEntryBySongKey[songKey]
                ?.takeIf { entry -> entry.request.operationId == operationId }
            val requiresExplicitResume = DownloadExecutionHosts.default
                .requiresExplicitResume(context, operationId)
            val alreadyPresent = shouldSkipDownload(context, song) ||
                songKey in fastCompletedSongKeys
            when {
                candidate.cancelled -> {
                    candidate.workingFile?.let(workingFilesToDelete::add)
                    settledSongKeys += songKey
                    operationId?.let(settledOperationIds::add)
                }
                alreadyPresent && durableEntry?.state in
                    DIRECT_CACHED_COMPLETION_SOURCE_STATES -> {
                    directSettlements += PendingDownloadRecoveryDirectSettlement(
                        song = song,
                        operationId = checkNotNull(operationId),
                        attemptId = durableEntry?.request?.attemptId,
                        workingFile = candidate.workingFile
                    )
                    // CAS 失败时必须仍能回到共享泵/恢复入口，不能先删掉队列证据
                    resumableSongs += song
                }
                alreadyPresent && durableEntry?.state in
                    IN_FLIGHT_OPERATION_STATES +
                        listOf(WAITING_STORAGE_MUTATION_OPERATION_STATE) -> {
                    // post-core 或目录等待状态必须走各自的恢复路径，不能用缓存命中
                    // 捷径把 operation 从持久队列中抹掉
                    resumableSongs += song
                }
                alreadyPresent -> {
                    candidate.workingFile?.let(workingFilesToDelete::add)
                    settledSongKeys += songKey
                    operationId?.let(settledOperationIds::add)
                }
                songKey in externallyStoppedSongKeys || requiresExplicitResume -> {
                    explicitResumeKeys += songKey
                }
                else -> {
                    resumableSongs += song
                }
            }
        }
        return ClassifiedDownloadRecoveryCandidates(
            resumableSongs, settledSongKeys, settledOperationIds, workingFilesToDelete, directSettlements, explicitResumeKeys
        )
    }
}
