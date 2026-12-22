package moe.ouom.neriplayer.core.download.manager.runtime

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.MobileDataDownloadBatchIdentity
import moe.ouom.neriplayer.core.download.MobileDataDownloadInterruptionRequest
import moe.ouom.neriplayer.core.download.PendingDownloadRecoveryPlan
import moe.ouom.neriplayer.core.download.RecoveryDirectSettlementResult
import moe.ouom.neriplayer.core.download.WifiBoundNetworkPolicySnapshot
import moe.ouom.neriplayer.core.download.artifact.*
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.IN_FLIGHT_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.REUSABLE_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.core.download.execution.worker.WifiBoundDownloadWakeWorker
import moe.ouom.neriplayer.core.download.generation.DownloadRequestGenerationTracker
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.manager.admission.*
import moe.ouom.neriplayer.core.download.manager.admission.isDownloadClearFenceActive
import moe.ouom.neriplayer.core.download.manager.batch.*
import moe.ouom.neriplayer.core.download.manager.batch.request.DownloadBatchRequests
import moe.ouom.neriplayer.core.download.manager.batch.request.purgeSettledRecoveryEntries
import moe.ouom.neriplayer.core.download.manager.catalog.*
import moe.ouom.neriplayer.core.download.manager.facade.*
import moe.ouom.neriplayer.core.download.manager.facade.DownloadRecoveryTriggersPort
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadPendingRecovery
import moe.ouom.neriplayer.core.download.manager.state.*
import moe.ouom.neriplayer.core.download.policy.*
import moe.ouom.neriplayer.core.download.policy.PendingDownloadRecoveryCandidate
import moe.ouom.neriplayer.core.download.policy.hasWifiBoundNetworkPolicyDownloads
import moe.ouom.neriplayer.core.download.policy.isMobileDataDownloadInterruptionSnapshotCurrent
import moe.ouom.neriplayer.core.download.policy.resolveMobileDataDownloadInterruptionTaskCount
import moe.ouom.neriplayer.core.download.policy.shouldDeferPendingDownloadRecoveryForNetwork
import moe.ouom.neriplayer.core.download.policy.shouldDeferQueuedDownloadStartForNetwork
import moe.ouom.neriplayer.core.download.policy.shouldPauseDownloadForWifiDisconnect
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.deleteWorkingDownloadArtifacts
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.download.toRoomBatchIdentity
import moe.ouom.neriplayer.core.player.download.*
import moe.ouom.neriplayer.core.player.download.network.DownloadNetworkRecoveryMonitor
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadTask
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

internal val NETWORK_POLICY_OPERATION_STATES = (
    moe.ouom.neriplayer.core.download.execution.persistence.REUSABLE_OPERATION_STATES +
        moe.ouom.neriplayer.core.download.execution.persistence.IN_FLIGHT_OPERATION_STATES +
        WAITING_STORAGE_MUTATION_OPERATION_STATE
    ).distinct()

internal suspend fun captureNetworkPolicyBatchIdentities(
    context: Context,
    stableKeys: Collection<String>
): List<MobileDataDownloadBatchIdentity> {
    val keys = stableKeys.map(String::trim).filter(String::isNotBlank).toSet()
    if (keys.isEmpty()) return emptyList()
    return try {
        DownloadExecutionRoomStore.findOpenBatchIdentitiesForStableKeys(
            context = context.applicationContext,
            stableKeys = keys
        )
            .map { identity ->
                MobileDataDownloadBatchIdentity(
                    batchId = identity.batchId,
                    generation = identity.generation
                )
            }
            .distinct()
            .sortedWith(
                compareBy<MobileDataDownloadBatchIdentity> { identity -> identity.batchId }
                    .thenBy { identity -> identity.generation }
            )
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        NPLogger.w(
            TAG,
            "捕获批次网络策略身份失败，保守不扩大恢复范围: ${error.message}",
            error
        )
        emptyList()
    }
}

internal suspend fun durableNetworkPolicyBySongKey(
    context: Context
): Map<String, Boolean> {
    return try {
        DownloadExecutionRoomStore.readLatestOperationNetworkPoliciesByStatesAnyLibrary(
            context = context.applicationContext,
            states = NETWORK_POLICY_OPERATION_STATES,
            excludeUserStoppedOperations = true
        )
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        NPLogger.w(
            TAG,
            "读取持久下载网络策略投影失败，内存任务按仅 WIFI 保守处理: " +
                "error=${error.message}",
            error
        )
        emptyMap()
    }
}

private suspend fun wifiOnlySongKeys(context: Context): Set<String> {
    return try {
        NeriUserDataDatabase.getInstance(context).downloadOperationDao()
            .findWifiOnlyStableKeys(NETWORK_POLICY_OPERATION_STATES).toSet()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        NPLogger.w(TAG, "读取自动下载歌曲失败，仍计入移动网络确认: error=${error.message}", error)
        emptySet()
    }
}

internal suspend fun wifiBoundSongsForNetworkPolicy(
    context: Context,
    songs: List<SongItem>
): List<SongItem> {
    val distinctSongs = songs.distinctBy(SongItem::stableKey)
    if (distinctSongs.isEmpty()) {
        return emptyList()
    }
    val requiresWifiBySongKey = durableWifiRequirementBySongKey(
        context = context,
        songKeys = distinctSongs.map(SongItem::stableKey)
    )
    return distinctSongs.filter { song ->
        shouldPauseDownloadForWifiDisconnect(
            requiresWifiNetwork = requiresWifiBySongKey[song.stableKey()] ?: true
        )
    }
}

internal suspend fun durableWifiRequirementBySongKey(
    context: Context,
    songKeys: Collection<String>
): Map<String, Boolean> {
    val requestedSongKeys = songKeys.map(String::trim)
        .filter(String::isNotBlank)
        .toSet()
    if (requestedSongKeys.isEmpty()) {
        return emptyMap()
    }
    return try {
        DownloadExecutionRoomStore.readLatestOperationNetworkPoliciesForStableKeys(
            context = context.applicationContext,
            stableKeys = requestedSongKeys,
            states = NETWORK_POLICY_OPERATION_STATES,
            excludeUserStoppedOperations = true
        )
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        NPLogger.w(
            TAG,
            "读取下载网络策略失败，按仅 WIFI 保守处理: error=${error.message}",
            error
        )
        emptyMap()
    }
}

internal fun scheduleWifiBoundDownloadWakeTasks(
    context: Context,
    songKeys: Set<String>
) {
    if (songKeys.isEmpty()) {
        return
    }
    val scheduled = WifiBoundDownloadWakeWorker.scheduleAll(
        context = context.applicationContext
    )
    if (!scheduled) {
        NPLogger.w(
            TAG,
            "登记批量 WIFI 恢复唤醒失败: songs=${songKeys.size}"
        )
    }
}

private data class NetworkPolicyRecoveryCandidates(
    val recoveryPlan: PendingDownloadRecoveryPlan,
    val waitingTaskSongs: List<SongItem>,
    val directSettlementResult: RecoveryDirectSettlementResult
)

internal interface DownloadNetworkPolicyPort {
    suspend fun deferQueuedDownloadStartForNetworkPolicyIfNeeded(
        context: Context,
        songs: List<SongItem>,
        attemptIdsBySongKey: Map<String, Long>,
        requestGeneration: Long,
        reason: String,
        deferForNetworkPolicy: Boolean
    ): Set<String>
}

internal class DownloadNetworkPolicy(
    private val admission: DownloadAdmission,
    private val batchRequests: DownloadBatchRequests,
    private val networkPolicy: DownloadNetworkPolicyState,
    private val networkPolicyPause: DownloadNetworkPolicyPause,
    private val requestGenerationTracker: DownloadRequestGenerationTracker,
    private val taskStore: DownloadTaskStore,
    private val audioCancellation: AudioDownloadCancellation,
    private val audioNetworkRecovery: DownloadNetworkRecoveryMonitor,
    private val downloadTaskPresentationUpdates: DownloadTaskPresentationUpdates,
    private val downloadRecoveryTriggersPort: DownloadRecoveryTriggersPort,
    private val downloadPendingRecovery: DownloadPendingRecovery
) {
    internal suspend fun deferPendingDownloadRecoveryForNetworkPolicyIfNeeded(
        context: Context,
        reason: String,
        admissionTicket: Long
    ): Set<String> {
        if (!admission.isDownloadAdmissionTicketCurrent(context, admissionTicket)) {
            return emptySet()
        }
        if (ManagedDownloadDirectoryMutationFence.isActive(context)) {
            NPLogger.d(
                TAG,
                "目录迁移期间不改写网络等待状态，迁移完成后再恢复: reason=$reason"
            )
            return emptySet()
        }
        val networkType = context.currentDownloadNetworkTypeOrNull()
        if (!shouldDeferPendingDownloadRecoveryForNetwork(
                networkType = networkType,
                mobileDataOverrideAllowed = networkPolicy.mobileDataOverrideAllowed
            )
        ) {
            return emptySet()
        }
        val networkPolicyEpoch = networkPolicy.wifiBoundPolicyEpoch()
        val networkGeneration = audioNetworkRecovery.currentDownloadNetworkGeneration()

        val rehomeAdmitted = admission.admitDownloadMutation(context, admissionTicket) {
            DownloadExecutionRoomStore.rehomeActiveOperationsToCurrentLibrary(context)
        }
        if (!rehomeAdmitted || ManagedDownloadDirectoryMutationFence.isActive(context)) {
            return emptySet()
        }
        val (recoveryPlan, waitingTaskSongs, directSettlementResult) =
            prepareNetworkPolicyRecovery(context, admissionTicket) ?: return emptySet()
        val resumableSongKeys = recoveryPlan.resumableSongs
            .asSequence()
            .filterNot { song ->
                song.stableKey() in directSettlementResult.settledSongKeys
            }
            .mapTo(linkedSetOf()) { song -> song.stableKey() }
        val wifiBoundResumableSongs = recoveryPlan.recoveryCandidates
            .asSequence()
            .filter { candidate ->
                candidate.song.stableKey() in resumableSongKeys &&
                    shouldPauseDownloadForWifiDisconnect(candidate.requiresWifiNetwork)
            }
            .map(PendingDownloadRecoveryCandidate::song)
            .toList()
        val wifiBoundWaitingSongs = wifiBoundSongsForNetworkPolicy(
            context = context,
            songs = waitingTaskSongs.filterNot { song ->
                song.stableKey() in directSettlementResult.settledSongKeys
            }
        )
        val waitingSongs = (wifiBoundResumableSongs + wifiBoundWaitingSongs)
            .distinctBy(SongItem::stableKey)
        if (waitingSongs.isEmpty()) {
            return emptySet()
        }

        return applyStartupRecoveryNetworkPolicy(
            context, reason, admissionTicket, waitingSongs, networkType, networkPolicyEpoch, networkGeneration
        )
    }

    internal fun currentWaitingNetworkTaskSongs(): List<SongItem> {
        return taskStore.currentTasks()
            .asSequence()
            .filter { task -> task.status == DownloadStatus.WAITING_NETWORK }
            .map(DownloadTask::song)
            .distinctBy { song -> song.stableKey() }
            .toList()
    }

    internal fun currentActiveNetworkPolicyTasks(): List<DownloadTask> {
        return taskStore.currentTasks().filter { task ->
            task.status == DownloadStatus.QUEUED || task.status == DownloadStatus.DOWNLOADING
        }
    }

    internal suspend fun captureWifiBoundNetworkPolicySnapshot(
        context: Context,
        candidateTasks: List<DownloadTask> = currentActiveNetworkPolicyTasks()
    ): WifiBoundNetworkPolicySnapshot {
        val appContext = context.applicationContext
        val durableRequirements = durableNetworkPolicyBySongKey(appContext)
        val policyBoundTasks = candidateTasks
            .distinctBy { task -> task.song.stableKey() }
            .filter { task ->
                durableRequirements[task.song.stableKey()] ?: true
            }
        val waitingSongs = currentWaitingNetworkTaskSongs().filter { song ->
            durableRequirements[song.stableKey()] ?: true
        }
        val durableSongKeys = durableRequirements
            .filterValues { requiresWifiNetwork -> requiresWifiNetwork }
            .keys
        val policyBoundSongKeys = buildSet {
            policyBoundTasks.forEach { task -> add(task.song.stableKey()) }
            waitingSongs.forEach { song -> add(song.stableKey()) }
            addAll(durableSongKeys)
        }
        // 自动下载的歌曲可能还记在用户旧批次的名单里，不能由它把整个旧批次带进确认
        val wifiOnlySongKeys = wifiOnlySongKeys(appContext)
        val batchIdentities = captureNetworkPolicyBatchIdentities(
            context = appContext,
            stableKeys = policyBoundSongKeys - wifiOnlySongKeys
        )
        val pendingBatchSongKeys = try {
            DownloadExecutionRoomStore.findPendingStableKeysForOpenBatches(
                context = appContext,
                identities = batchIdentities.map { identity -> identity.toRoomBatchIdentity() }
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "读取网络等待批次成员失败，保留 operation 级等待: ${error.message}",
                error
            )
            emptySet()
        }
        val affectedSongKeys = policyBoundSongKeys + pendingBatchSongKeys
        val displayWaitingTasks = taskStore.currentTasks().filter { task ->
            (task.status == DownloadStatus.QUEUED ||
                task.status == DownloadStatus.DOWNLOADING) &&
                task.song.stableKey() in policyBoundSongKeys
        }
        return WifiBoundNetworkPolicySnapshot(
            policyBoundTasks = policyBoundTasks,
            displayWaitingTasks = displayWaitingTasks,
            waitingSongs = waitingSongs,
            durableSongKeys = durableSongKeys,
            policyBoundSongKeys = policyBoundSongKeys,
            affectedSongKeys = affectedSongKeys,
            batchIdentities = batchIdentities,
            wifiOnlySongKeys = wifiOnlySongKeys
        )
    }

    internal suspend fun pauseActiveDownloadsForNetworkPolicyIfNeeded(
        context: Context,
        networkType: TrafficNetworkType,
        reason: String,
        admissionTicket: Long? = null,
        networkGeneration: Long? = null
    ): Boolean {
        if (admissionTicket != null) {
            var paused = false
            val admitted = admission.admitArtifactRecoveryMutation(context, admissionTicket) {
                paused = pauseActiveDownloadsForNetworkPolicyIfNeeded(
                    context = context,
                    networkType = networkType,
                    reason = reason,
                    networkGeneration = networkGeneration
                )
            }
            return admitted && paused
        }
        if (networkType == TrafficNetworkType.WIFI) {
            return false
        }
        val interruptionSnapshotEpoch = networkPolicy.interruptionEpoch()
        val networkPolicyEpoch = networkPolicy.wifiBoundPolicyEpoch()
        val capturedNetworkGeneration = networkGeneration
            ?: audioNetworkRecovery.currentDownloadNetworkGeneration()
        val policySnapshot = captureWifiBoundNetworkPolicySnapshot(
            context = context,
            candidateTasks = currentActiveNetworkPolicyTasks()
        )
        if (!hasWifiBoundNetworkPolicyDownloads(
                activeTaskCount = policySnapshot.policyBoundTasks.size,
                persistedQueuedCount = policySnapshot.durableSongKeys.size +
                    policySnapshot.waitingSongs.size
            )
        ) {
            return false
        }
        if (!admission.isWifiBoundNetworkPolicyStillRequired(context, networkPolicyEpoch)) {
            NPLogger.d(TAG, "活动下载网络策略已过期，保留 WIFI 恢复路径: reason=$reason")
            return false
        }
        NPLogger.w(
            TAG,
            "非 WIFI 网络下检测到仅 WIFI 下载，先暂停并等待用户选择: " +
                "reason=$reason, networkType=$networkType, " +
                "activeTasks=${policySnapshot.policyBoundTasks.size}, " +
                "persisted=${policySnapshot.durableSongKeys.size}, " +
                "waiting=${policySnapshot.waitingSongs.size}, " +
                "affected=${policySnapshot.taskCount}"
        )
        val paused = networkPolicyPause.pauseDownloadTasksForNetworkPolicy(
            context = context,
            policySnapshot = policySnapshot,
            networkPolicyEpoch = networkPolicyEpoch,
            networkGeneration = capturedNetworkGeneration
        )
        if (paused) {
            publishMobileDataDownloadInterruptionRequestIfNeeded(
                context = context,
                networkType = networkType,
                fallbackTaskCount = policySnapshot.taskCount.coerceAtLeast(1),
                reason = reason,
                authoritativeTaskCount = policySnapshot.taskCount,
                interruptionSnapshotEpoch = interruptionSnapshotEpoch,
                batchIdentities = policySnapshot.batchIdentities,
                networkGeneration = capturedNetworkGeneration
            )
        }
        if (!paused) {
            admission.recoverWifiBoundDownloadsIfNetworkPolicyExpired(
                context = context,
                snapshotEpoch = networkPolicyEpoch,
                reason = "active_network_policy_stale_$reason"
            )
        }
        return paused
    }

    internal suspend fun pauseActiveDownloadsForUnknownNetwork(
        context: Context,
        reason: String,
        admissionTicket: Long? = null
    ): Boolean {
        if (admissionTicket != null) {
            var paused = false
            val admitted = admission.admitArtifactRecoveryMutation(context, admissionTicket) {
                paused = pauseActiveDownloadsForUnknownNetwork(
                    context = context,
                    reason = reason
                )
            }
            return admitted && paused
        }
        val networkPolicyEpoch = networkPolicy.wifiBoundPolicyEpoch()
        if (!admission.isWifiBoundNetworkPolicyStillRequired(context, networkPolicyEpoch)) {
            return false
        }
        val policySnapshot = captureWifiBoundNetworkPolicySnapshot(
            context = context,
            candidateTasks = currentActiveNetworkPolicyTasks()
        )
        val paused = networkPolicyPause.pauseDownloadTasksForNetworkPolicy(
            context = context,
            policySnapshot = policySnapshot,
            networkPolicyEpoch = networkPolicyEpoch
        )
        if (paused) {
            NPLogger.w(
                TAG,
                "下载网络状态未知，已保守暂停仅 WIFI 下载: reason=$reason"
            )
        }
        return paused
    }

    internal suspend fun deferQueuedDownloadStartForNetworkPolicyIfNeeded(
        context: Context,
        songs: List<SongItem>,
        attemptIdsBySongKey: Map<String, Long>,
        requestGeneration: Long,
        reason: String,
        deferForNetworkPolicy: Boolean
    ): Set<String> {
        val networkType = context.currentDownloadNetworkTypeOrNull()
        if (
            !shouldDeferQueuedDownloadStartForNetwork(
                networkType = networkType,
                mobileDataOverrideAllowed = networkPolicy.mobileDataOverrideAllowed,
                deferForNetworkPolicy = deferForNetworkPolicy
            )
        ) {
            return emptySet()
        }
        val networkPolicyEpoch = networkPolicy.wifiBoundPolicyEpoch()
        val networkGeneration = audioNetworkRecovery.currentDownloadNetworkGeneration()

        val eligibleSongs = songs
            .distinctBy { song -> song.stableKey() }
            .filter { song ->
                val songKey = song.stableKey()
                attemptIdsBySongKey.containsKey(songKey) &&
                    requestGenerationTracker.isCurrent(songKey, requestGeneration)
            }
        val waitingSongs = wifiBoundSongsForNetworkPolicy(
            context = context,
            songs = eligibleSongs
        )
        if (waitingSongs.isEmpty()) {
            return emptySet()
        }

        val waitingKeys = waitingSongs.mapTo(linkedSetOf()) { song -> song.stableKey() }
        val waitingBatchIdentities = captureNetworkPolicyBatchIdentities(
            context = context,
            stableKeys = waitingKeys
        )
        val waitingStateCommitted = admission.mutateWifiBoundNetworkPolicyIfStillRequired(
            context = context,
            snapshotEpoch = networkPolicyEpoch
        ) {
            audioCancellation.pauseDownloadsForNetworkPolicy(waitingKeys)
            waitingSongs.forEach { song ->
                val songKey = song.stableKey()
                downloadTaskPresentationUpdates.updateTaskStatusImpl(
                    songKey = songKey,
                    status = DownloadStatus.WAITING_NETWORK,
                    expectedAttemptId = attemptIdsBySongKey[songKey]
                )
            }
            networkPolicy.revokeMobileDataOverride()
        }
        if (!waitingStateCommitted) {
            NPLogger.d(TAG, "排队启动网络策略已过期，保留 WIFI 恢复路径: reason=$reason")
            return emptySet()
        }
        if (waitingBatchIdentities.isNotEmpty()) {
            runCatching {
                DownloadExecutionRoomStore.markBatchesNetworkWaiting(
                    context = context.applicationContext,
                    identities = waitingBatchIdentities.map { identity -> identity.toRoomBatchIdentity() },
                    networkGeneration = networkGeneration,
                    expectedNetworkGeneration = null
                )
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "持久化排队批次网络等待状态失败: ${error.message}",
                    error
                )
            }
        }
        NPLogger.w(
            TAG,
            "下载启动网络尚未确认，已保守等待: reason=$reason, " +
                "networkType=${networkType ?: "UNKNOWN"}, count=${waitingSongs.size}"
        )
        networkType?.let { confirmedNetworkType ->
            publishMobileDataDownloadInterruptionRequestIfNeeded(
                context = context,
                networkType = confirmedNetworkType,
                fallbackTaskCount = waitingSongs.size,
                reason = reason,
                forceAuthoritativeRecount = true,
                batchIdentities = waitingBatchIdentities,
                networkGeneration = networkGeneration
            )
        }
        scheduleWifiBoundDownloadWakeTasks(context, waitingKeys)
        admission.recoverWifiBoundDownloadsIfNetworkPolicyExpired(
            context = context,
            snapshotEpoch = networkPolicyEpoch,
            reason = "queued_network_policy_stale_$reason"
        )
        return waitingKeys
    }

    internal suspend fun publishMobileDataDownloadInterruptionRequestIfNeeded(
        context: Context,
        networkType: TrafficNetworkType,
        fallbackTaskCount: Int,
        reason: String,
        authoritativeTaskCount: Int? = null,
        forceAuthoritativeRecount: Boolean = false,
        interruptionSnapshotEpoch: Long? = null,
        batchIdentities: Collection<MobileDataDownloadBatchIdentity> = emptyList(),
        networkGeneration: Long = audioNetworkRecovery.currentDownloadNetworkGeneration()
    ) {
        networkPolicy.interruptionRequestMutex.withLock {
            val capturedBatchIdentities = batchIdentities
                .distinct()
                .sortedWith(
                    compareBy<MobileDataDownloadBatchIdentity> { identity -> identity.batchId }
                        .thenBy { identity -> identity.generation }
                )
            if (downloadRecoveryTriggersPort.onWifiBoundDownloadNetworkRestoredImpl(context, "dialog_$reason", networkGeneration)) {
                return@withLock
            }
            val publicationEpoch = interruptionSnapshotEpoch
                ?: networkPolicy.interruptionEpoch()
            if (!isMobileDataDownloadInterruptionSnapshotCurrent(
                    snapshotEpoch = publicationEpoch,
                    currentEpoch = networkPolicy.interruptionEpoch()
                )
            ) {
                NPLogger.d(TAG, "移动网络下载提示统计已过期: reason=$reason")
                return@withLock
            }
            if (isDownloadClearFenceActive(context.applicationContext)) {
                return@withLock
            }
            val existingRequest = networkPolicy.currentInterruptionRequest
            val requestScopeChanged = existingRequest != null &&
                (existingRequest.networkGeneration != networkGeneration ||
                    existingRequest.batchIdentities != capturedBatchIdentities)
            val normalizedFallbackTaskCount = fallbackTaskCount.coerceAtLeast(1)
            if (
                existingRequest != null &&
                    !requestScopeChanged &&
                    authoritativeTaskCount == null &&
                    !forceAuthoritativeRecount &&
                    existingRequest.networkType == networkType &&
                    normalizedFallbackTaskCount <= existingRequest.taskCount
            ) {
                if (downloadRecoveryTriggersPort.onWifiBoundDownloadNetworkRestoredImpl(context, "dialog_recheck_$reason", networkGeneration)) {
                    return@withLock
                }
                return@withLock
            }
            if (
                existingRequest == null &&
                    !DownloadHosts.environment.mobileDataHighRiskPromptEnabled()
            ) {
                NPLogger.d(
                    TAG,
                    "移动网络下载提示已关闭，任务保持等待 WIFI: reason=$reason, " +
                        "networkType=$networkType, taskCount=${fallbackTaskCount.coerceAtLeast(1)}"
                )
                return@withLock
            }
            val observedTaskCount = authoritativeTaskCount ?: when {
                forceAuthoritativeRecount ||
                    existingRequest == null ||
                    fallbackTaskCount > existingRequest.taskCount -> {
                    observeWifiBoundMobileDataTaskCount(context)
                }

                else -> null
            }
            if (downloadRecoveryTriggersPort.onWifiBoundDownloadNetworkRestoredImpl(context, "dialog_recheck_$reason", networkGeneration)) {
                return@withLock
            }
            if (
                !isMobileDataDownloadInterruptionSnapshotCurrent(
                    snapshotEpoch = publicationEpoch,
                    currentEpoch = networkPolicy.interruptionEpoch()
                ) ||
                    isDownloadClearFenceActive(context.applicationContext)
            ) {
                NPLogger.d(TAG, "移动网络下载提示发布已过期: reason=$reason")
                return@withLock
            }
            publishCurrentMobileDataInterruptionLocked(
                context, reason, networkType, networkGeneration, capturedBatchIdentities,
                publicationEpoch, requestScopeChanged, existingRequest, observedTaskCount, fallbackTaskCount
            )
        }
    }

    internal suspend fun observeWifiBoundMobileDataTaskCount(context: Context): Int? {
        return runCatching {
            captureWifiBoundNetworkPolicySnapshot(
                context = context,
                candidateTasks = currentActiveNetworkPolicyTasks()
            ).taskCount
        }.onFailure { error ->
            NPLogger.w(
                TAG,
                "重算移动网络下载提示数量失败，保留当前入口计数: " +
                    "reason=${error.message}",
                error
            )
        }.getOrNull()
    }

    private suspend fun prepareNetworkPolicyRecovery(
        context: Context,
        admissionTicket: Long
    ): NetworkPolicyRecoveryCandidates? {
        val recoveryPlan = downloadPendingRecovery.resolvePendingDownloadRecoveryPlan(context)
        if (!admission.isDownloadAdmissionTicketCurrent(context, admissionTicket)) {
            return null
        }
        val waitingTaskSongs = currentWaitingNetworkTaskSongs()
        val recoverableWaitingKeys = recoveryPlan.recoveryCandidateKeys +
            waitingTaskSongs.mapTo(linkedSetOf()) { song -> song.stableKey() }
        if (!admission.admitDownloadMutation(context, admissionTicket) {
                taskStore.removeObsoleteWaitingNetworkTasks(recoverableWaitingKeys)
            }
        ) {
            return null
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
                context = context,
                operationIds = recoveryPlan.settledOperationIds +
                    directSettlementResult.settledOperationIds,
                songKeys = recoveryPlan.settledSongKeys +
                    directSettlementResult.settledSongKeys
            )
        }
        if (!settledEntriesPurged) {
            return null
        }
        if (recoveryPlan.recoveryCandidates.isEmpty() && waitingTaskSongs.isEmpty()) {
            if (recoveryPlan.pendingQueuedDownloads.isEmpty() && recoveryPlan.pendingDownloads.isEmpty()) {
                if (!admission.admitDownloadMutation(context, admissionTicket) {
                        DownloadExecutionRoomStore.purgeAllCancelled(context)
                    }
                ) {
                    return null
                }
            }
            return null
        }
        return NetworkPolicyRecoveryCandidates(recoveryPlan, waitingTaskSongs, directSettlementResult)
    }

    private suspend fun applyStartupRecoveryNetworkPolicy(
        context: Context,
        reason: String,
        admissionTicket: Long,
        waitingSongs: List<SongItem>,
        networkType: TrafficNetworkType?,
        networkPolicyEpoch: Long,
        networkGeneration: Long
    ): Set<String> {
        val waitingSongKeys = waitingSongs.mapTo(linkedSetOf()) { song -> song.stableKey() }
        val waitingBatchIdentities = captureNetworkPolicyBatchIdentities(
            context = context,
            stableKeys = waitingSongKeys
        )
        var waitingStateCommitted = false
        val waitingStateAdmitted = admission.admitDownloadMutation(context, admissionTicket) {
            waitingStateCommitted = admission.mutateWifiBoundNetworkPolicyIfStillRequired(
                context = context,
                snapshotEpoch = networkPolicyEpoch
            ) {
                audioCancellation.pauseDownloadsForNetworkPolicy(waitingSongKeys)
                taskStore.ensureDownloadTasks(
                    songs = waitingSongs,
                    status = DownloadStatus.WAITING_NETWORK
                )
                taskStore.applyWaitingNetworkStatus(
                    taskStore.currentTasks().filter { it.song.stableKey() in waitingSongKeys }
                )
                networkPolicy.revokeMobileDataOverride()
            }
        }
        if (!waitingStateAdmitted || !waitingStateCommitted) {
            NPLogger.d(TAG, "启动恢复网络策略已过期，保留 WIFI 恢复路径: reason=$reason")
            return emptySet()
        }
        if (waitingBatchIdentities.isNotEmpty()) {
            runCatching {
                DownloadExecutionRoomStore.markBatchesNetworkWaiting(
                    context = context.applicationContext,
                    identities = waitingBatchIdentities.map { identity -> identity.toRoomBatchIdentity() },
                    networkGeneration = networkGeneration,
                    expectedNetworkGeneration = null
                )
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "持久化启动恢复批次网络等待状态失败: ${error.message}",
                    error
                )
            }
        }
        if (!admission.isDownloadAdmissionTicketCurrent(context, admissionTicket)) {
            return emptySet()
        }
        if (!admission.admitDownloadMutation(context, admissionTicket) {
                scheduleWifiBoundDownloadWakeTasks(context, waitingSongKeys)
            }
        ) {
            return emptySet()
        }
        NPLogger.w(
            TAG,
            "启动下载恢复网络尚未确认，已保守等待: reason=$reason, " +
                "networkType=${networkType ?: "UNKNOWN"}, count=${waitingSongs.size}"
        )
        networkType?.let { confirmedNetworkType ->
            if (!admission.admitDownloadMutation(context, admissionTicket) {
                    publishMobileDataDownloadInterruptionRequestIfNeeded(
                        context = context,
                        networkType = confirmedNetworkType,
                        fallbackTaskCount = waitingSongs.size,
                        reason = reason,
                        forceAuthoritativeRecount = true,
                        batchIdentities = waitingBatchIdentities,
                        networkGeneration = networkGeneration
                    )
                }
            ) {
                return emptySet()
            }
        }
        if (!admission.admitDownloadMutation(context, admissionTicket) {
                admission.recoverWifiBoundDownloadsIfNetworkPolicyExpired(
                    context = context,
                    snapshotEpoch = networkPolicyEpoch,
                    reason = "startup_network_policy_stale_$reason"
                )
            }
        ) {
            return emptySet()
        }
        return waitingSongKeys
    }

    private fun publishCurrentMobileDataInterruptionLocked(
        context: Context,
        reason: String,
        networkType: TrafficNetworkType,
        networkGeneration: Long,
        capturedBatchIdentities: List<MobileDataDownloadBatchIdentity>,
        publicationEpoch: Long,
        requestScopeChanged: Boolean,
        existingRequest: MobileDataDownloadInterruptionRequest?,
        observedTaskCount: Int?,
        fallbackTaskCount: Int
    ) {
        val normalizedTaskCount = resolveMobileDataDownloadInterruptionTaskCount(
            existingTaskCount = existingRequest?.taskCount,
            observedTaskCount = observedTaskCount,
            fallbackTaskCount = fallbackTaskCount
        )
        if (normalizedTaskCount == 0) {
            if (existingRequest != null) {
                networkPolicy.dismissInterruptionRequest()
            }
            NPLogger.d(
                TAG,
                "移动网络下载提示权威重算为空，撤销提示: reason=$reason"
            )
            return
        }
        if (existingRequest != null && !requestScopeChanged) {
            if (existingRequest.taskCount != normalizedTaskCount) {
                val updatedRequest = existingRequest.copy(
                    taskCount = normalizedTaskCount
                )
                networkPolicy.publishInterruptionRequest(updatedRequest)
                if (
                    !isMobileDataDownloadInterruptionSnapshotCurrent(
                        snapshotEpoch = publicationEpoch,
                        currentEpoch = networkPolicy.interruptionEpoch()
                    ) ||
                        isDownloadClearFenceActive(context.applicationContext)
                ) {
                    networkPolicy.withdrawInterruptionRequestIfCurrent(updatedRequest.id)
                    return
                }
            }
            NPLogger.d(
                TAG,
                "移动网络下载确认请求已存在，更新等待数量: reason=$reason, " +
                    "requestId=${existingRequest.id}, taskCount=$normalizedTaskCount"
            )
            return
        }
        val request = MobileDataDownloadInterruptionRequest(
            id = networkPolicy.nextInterruptionRequestId(),
            networkType = networkType,
            taskCount = normalizedTaskCount,
            batchIdentities = capturedBatchIdentities,
            networkGeneration = networkGeneration
        )
        networkPolicy.publishInterruptionRequest(request)
        if (
            !isMobileDataDownloadInterruptionSnapshotCurrent(
                snapshotEpoch = publicationEpoch,
                currentEpoch = networkPolicy.interruptionEpoch()
            ) ||
            isDownloadClearFenceActive(context.applicationContext)
        ) {
            networkPolicy.withdrawInterruptionRequestIfCurrent(request.id)
            return
        }
        NPLogger.w(
            TAG,
            "已发出移动网络下载确认请求: reason=$reason, networkType=$networkType, " +
                "taskCount=${request.taskCount}, requestId=${request.id}"
        )
    }
}
