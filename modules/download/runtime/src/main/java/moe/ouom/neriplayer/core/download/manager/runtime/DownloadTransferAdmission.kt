package moe.ouom.neriplayer.core.download.manager.runtime

import android.content.Context
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.MobileDataDownloadBatchIdentity
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.artifact.*
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactClaim
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactState
import moe.ouom.neriplayer.core.download.enrichment.AssetEnrichmentCoordinator
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.core.download.generation.DownloadRequestGenerationTracker
import moe.ouom.neriplayer.core.download.manager.admission.*
import moe.ouom.neriplayer.core.download.manager.admission.isDownloadClearFenceActive
import moe.ouom.neriplayer.core.download.manager.batch.*
import moe.ouom.neriplayer.core.download.manager.catalog.*
import moe.ouom.neriplayer.core.download.manager.facade.*
import moe.ouom.neriplayer.core.download.manager.state.*
import moe.ouom.neriplayer.core.download.policy.*
import moe.ouom.neriplayer.core.download.policy.shouldDeferDownloadExecutionForNetwork
import moe.ouom.neriplayer.core.download.resource.permit.DownloadTransferPermitRegistry
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.download.toRoomBatchIdentity
import moe.ouom.neriplayer.core.player.download.*
import moe.ouom.neriplayer.core.player.download.network.DownloadNetworkRecoveryMonitor
import moe.ouom.neriplayer.core.player.download.runtime.AudioDownloadCancellation
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

/** 清空后残留的传输 lease 只在确认没有 durable owner 后回收 */
internal const val ORPHANED_TRANSFER_LEASE_MIN_AGE_MS = 2_000L

private suspend fun persistOperationNetworkWait(
    context: Context,
    request: DownloadExecutionRequest,
    networkGeneration: Long,
    effectiveAttemptId: Long?
): MobileDataDownloadBatchIdentity? {
    val requestBatchIdentity = request.batchId?.let { batchId ->
        request.batchGeneration?.let { generation ->
            MobileDataDownloadBatchIdentity(batchId, generation)
        }
    }
    requestBatchIdentity?.let { identity ->
        runCatching {
            DownloadExecutionRoomStore.markBatchesNetworkWaiting(
                context = context.applicationContext,
                identities = listOf(identity.toRoomBatchIdentity()),
                networkGeneration = networkGeneration,
                expectedNetworkGeneration = null
            )
        }.onFailure { error ->
            NPLogger.w(
                TAG,
                "持久化执行批次网络等待状态失败: operationId=${request.operationId}, " +
                    "error=${error.message}",
                error
            )
        }
    }
    if (effectiveAttemptId != null) {
        runCatching {
            DownloadExecutionRoomStore.upsert(
                context = context,
                request = request.copy(attemptId = effectiveAttemptId),
                state = "RETRYABLE"
            )
            DownloadExecutionRoomStore.updateState(
                context = context,
                operationId = request.operationId,
                state = "RETRYABLE",
                errorCode = "NETWORK_POLICY_WAITING"
            )
        }.onFailure { error ->
            NPLogger.w(
                TAG,
                "写入 WIFI 下载等待状态失败: operationId=${request.operationId}, " +
                    "error=${error.message}",
                error
            )
        }
    }
    return requestBatchIdentity
}

internal fun isLiveArtifactLeaseOwner(
    candidateOwnsLease: Boolean,
    payloadReadable: Boolean,
    headerInLiveState: Boolean,
    executionActive: Boolean,
    enrichmentActive: Boolean,
    explicitlyCancelled: Boolean
): Boolean {
    if (explicitlyCancelled || (!executionActive && !enrichmentActive)) return false
    return if (payloadReadable) candidateOwnsLease else headerInLiveState
}

internal interface DownloadTransferAdmissionPort {
    suspend fun reclaimOrphanedTransferLeaseIfSafe(
        context: Context,
        song: SongItem,
        operationId: String?,
        leaseOwnerId: String?,
        artifactClaim: ManagedDownloadArtifactClaim?,
        userInitiated: Boolean
    ): ManagedDownloadArtifactClaim?
}

internal class DownloadTransferAdmission(
    private val admission: DownloadAdmission,
    private val assetEnrichmentCoordinator: AssetEnrichmentCoordinator,
    private val downloadAdmissionGate: DownloadAdmissionGate,
    private val downloadCancellation: DownloadCancellationState,
    private val executionState: DownloadExecutionState,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val networkPolicy: DownloadNetworkPolicyState,
    private val requestGenerationTracker: DownloadRequestGenerationTracker,
    private val taskStore: DownloadTaskStore,
    private val audioCancellation: AudioDownloadCancellation,
    private val audioNetworkRecovery: DownloadNetworkRecoveryMonitor,
    private val audioTransferPermits: DownloadTransferPermitRegistry,
    private val downloadNetworkPolicy: DownloadNetworkPolicy
) {
    internal suspend fun deferDownloadOperationExecutionForNetworkPolicyIfNeeded(
        context: Context,
        request: DownloadExecutionRequest,
        preparedAttemptId: Long?
    ): Boolean {
        val networkType = context.currentDownloadNetworkTypeOrNull()
        val networkGeneration = audioNetworkRecovery.currentDownloadNetworkGeneration()
        if (!shouldDeferDownloadExecutionForNetwork(
                requiresWifiNetwork = request.requiresWifiNetwork,
                networkType = networkType,
                mobileDataOverrideAllowed = networkPolicy.mobileDataOverrideAllowed && !request.wifiOnly
            )
        ) {
            return false
        }
        val networkPolicyEpoch = networkPolicy.wifiBoundPolicyEpoch()

        val songKey = request.song.stableKey()
        val durableAttemptIds = (preparedAttemptId ?: request.attemptId)
            ?.takeIf { attemptId -> attemptId > 0L }
            ?.let { attemptId -> mapOf(songKey to attemptId) }
            ?: emptyMap()
        if (!admission.isWifiBoundNetworkPolicyStillRequired(context, networkPolicyEpoch)) {
            NPLogger.d(
                TAG,
                "执行宿主网络策略已过期，保留 WIFI 恢复路径: operationId=${request.operationId}"
            )
            return false
        }
        var effectiveAttemptId: Long? = null
        val waitingStateCommitted = admission.mutateWifiBoundNetworkPolicyIfStillRequired(
            context = context,
            snapshotEpoch = networkPolicyEpoch
        ) {
            effectiveAttemptId = taskStore.ensureDownloadTasks(
                songs = listOf(request.song),
                status = DownloadStatus.WAITING_NETWORK,
                durableAttemptIds = durableAttemptIds
            )[songKey]
            effectiveAttemptId?.let { attemptId ->
                taskStore.updateTaskStatus(
                    songKey = songKey,
                    status = DownloadStatus.WAITING_NETWORK,
                    expectedAttemptId = attemptId
                )
            }
            // 自动下载等 WIFI 时，不能连带收回用户给其他下载的流量许可
            if (!request.wifiOnly) networkPolicy.revokeMobileDataOverride()
        }
        if (!waitingStateCommitted) {
            NPLogger.d(
                TAG,
                "执行宿主网络策略提交已过期，保留 WIFI 恢复路径: operationId=${request.operationId}"
            )
            return false
        }
        val requestBatchIdentity = persistOperationNetworkWait(context, request, networkGeneration, effectiveAttemptId)
        if (!admission.isWifiBoundNetworkPolicyStillRequired(context, networkPolicyEpoch)) {
            admission.recoverWifiBoundDownloadsIfNetworkPolicyExpired(
                context = context,
                snapshotEpoch = networkPolicyEpoch,
                reason = "execution_network_policy_stale"
            )
            return true
        }
        NPLogger.w(
            TAG,
            "下载执行宿主在非 WIFI 网络被阻止: operationId=${request.operationId}, " +
                "song=${request.song.name}, networkType=$networkType"
        )
        networkType?.takeUnless { request.wifiOnly }?.let { confirmedNetworkType ->
            downloadNetworkPolicy.publishMobileDataDownloadInterruptionRequestIfNeeded(
                context = context,
                networkType = confirmedNetworkType,
                fallbackTaskCount = 1,
                reason = "execution_network_policy",
                batchIdentities = listOfNotNull(requestBatchIdentity),
                networkGeneration = networkGeneration
            )
        }
        admission.recoverWifiBoundDownloadsIfNetworkPolicyExpired(
            context = context,
            snapshotEpoch = networkPolicyEpoch,
            reason = "execution_network_policy_publish_stale"
        )
        return true
    }

    internal suspend fun admitDownloadTransferStart(
        context: Context,
        song: SongItem,
        attemptId: Long,
        requestGeneration: Long,
        operationId: String?,
        admissionTicket: Long?
    ): Boolean {
        val appContext = context.applicationContext
        val songKey = song.stableKey()
        val effectiveAdmissionTicket = admissionTicket
            ?: downloadAdmissionGate.openTicketOrNull()
            ?: return false
        var transferRegistered = false

        suspend fun registerIfCurrent() {
            if (
                isDownloadClearFenceActive(appContext, stableKey = songKey) ||
                    downloadAdmissionGate.openTicketOrNull() != effectiveAdmissionTicket ||
                    !requestGenerationTracker.isCurrent(songKey, requestGeneration) ||
                    downloadCancellation.isCancelled(songKey) ||
                    !taskStore.isDownloadAttemptCurrent(songKey, attemptId) ||
                    (operationId != null &&
                        !DownloadExecutionRoomStore.isExecutionOwned(
                            context = appContext,
                            operationId = operationId,
                            stableKey = songKey
                        ))
            ) {
                return
            }

            taskStore.beginDownloadTransfer()
            var registrationSucceeded = false
            try {
                taskStore.registerActiveDownloadTask(
                    song = song,
                    expectedAttemptId = attemptId
                )
                val registeredTask = taskStore.findTask(songKey)
                if (
                    registeredTask == null ||
                        registeredTask.attemptId != attemptId ||
                        registeredTask.status != DownloadStatus.DOWNLOADING
                ) {
                    return
                }
                // 注册与取消标志重置放在同一把闸门内，清空开始后不会被旧协程重新打开
                audioCancellation.resetCancelFlag()
                registrationSucceeded = true
                transferRegistered = true
            } finally {
                if (!registrationSucceeded) {
                    taskStore.endDownloadTransfer()
                }
            }
        }

        val admitted = downloadAdmissionGate.admit(effectiveAdmissionTicket) {
            registerIfCurrent()
        }
        return admitted && transferRegistered
    }

    internal suspend fun reclaimOrphanedTransferLeaseIfSafe(
        context: Context,
        song: SongItem,
        operationId: String?,
        leaseOwnerId: String?,
        artifactClaim: ManagedDownloadArtifactClaim?,
        userInitiated: Boolean
    ): ManagedDownloadArtifactClaim? {
        val inFlight = artifactClaim as? ManagedDownloadArtifactClaim.InFlight
            ?: return artifactClaim
        if (!userInitiated) return artifactClaim
        val artifact = inFlight.artifact
        val leaseId = artifact.leaseId?.trim()?.takeIf(String::isNotBlank)
            ?: return artifactClaim
        val nowMs = System.currentTimeMillis()
        if (
            artifact.updatedAtMs <= 0L ||
                nowMs - artifact.updatedAtMs < ORPHANED_TRANSFER_LEASE_MIN_AGE_MS
        ) {
            return artifactClaim
        }
        val stableKey = song.stableKey()
        val hasLiveOwner = hasLiveDownloadTransferLeaseOwner(context, song, stableKey, operationId, leaseId)
            ?: return artifactClaim
        if (hasLiveOwner) return artifactClaim

        val released = try {
            managedDownloadArtifactCoordinator.settleLeaseAnyRoot(
                context = context.applicationContext,
                song = song,
                expectedLeaseId = leaseId,
                requestedState = ManagedDownloadArtifactState.FAILED_RETRYABLE,
                errorCode = "ORPHANED_TRANSFER_LEASE"
            )
        } catch (error: Exception) {
            NPLogger.w(
                TAG,
                "回收孤儿 artifact lease 失败，保留传输 lease: " +
                    "song=${song.name}, operationId=$operationId, error=${error.message}",
                error
            )
            false
        }
        if (!released) return artifactClaim
        NPLogger.d(
            TAG,
            "已回收无 owner 的 artifact lease，允许新 operation 接管: " +
                "song=${song.name}, operationId=$operationId, leaseId=$leaseId"
        )
        return try {
            managedDownloadArtifactCoordinator.claim(
                context = context.applicationContext,
                song = song,
                reconcileStorage = false,
                leaseOwnerId = leaseOwnerId,
                allowFreshTransferReclaim = true
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            NPLogger.w(
                TAG,
                "回收孤儿 lease 后重新 claim 失败，保留恢复路径: " +
                    "song=${song.name}, operationId=$operationId, error=${error.message}",
                error
            )
            artifactClaim
        }
    }

    private suspend fun hasLiveDownloadTransferLeaseOwner(
        context: Context,
        song: SongItem,
        stableKey: String,
        operationId: String?,
        leaseId: String
    ): Boolean? {
        val operationIds = try {
            DownloadExecutionRoomStore.findOperationIdsForSong(
                context = context.applicationContext,
                songKey = stableKey
            )
        } catch (error: Exception) {
            NPLogger.w(
                TAG,
                "读取 artifact lease owner 失败，保留传输 lease: " +
                    "song=${song.name}, operationId=$operationId, error=${error.message}",
                error
            )
            return null
        }
        val snapshots = try {
            DownloadExecutionRoomStore.readOperationSnapshots(
                context = context.applicationContext,
                operationIds = operationIds
            )
        } catch (error: Exception) {
            NPLogger.w(
                TAG,
                "读取 artifact lease owner 快照失败，保留传输 lease: " +
                    "song=${song.name}, operationId=$operationId, error=${error.message}",
                error
            )
            return null
        }
        // RETRYABLE/DEGRADED_COMPLETE/CANCEL_REQUESTED/STOPPED 都不等于当前
        // 有网络 owner；只要没有 executing owner，新用户代次就可以接管残留 lease。
        val liveOwnerStates = setOf(
            "PENDING_QUEUE",
            "QUEUED",
            WAITING_STORAGE_MUTATION_OPERATION_STATE,
            "RUNNING",
            "COMMITTING",
            "CORE_COMMITTED",
            "ASSETS_ENRICHING"
        )
        val normalizedOperationId = operationId?.trim()?.takeIf(String::isNotBlank)
        val explicitlyCancelledOperationIds = downloadCancellation.operationIdsOrEmpty(stableKey)
        // source_hint_json 可能因历史大载荷而无法解码。表头仍足以判断它是否
        // 真正处于活动态；缺失表头则表示 operation 已被清空，可以安全回收 lease。
        val headers = try {
            DownloadExecutionRoomStore.readOperationHeaders(
                context = context.applicationContext,
                operationIds = operationIds
            )
        } catch (error: Exception) {
            NPLogger.w(
                TAG,
                "读取 artifact lease owner 表头失败，保留传输 lease: " +
                    "song=${song.name}, operationId=$operationId, error=${error.message}",
                error
            )
            return null
        }
        return operationIds.any { candidateId ->
            // 当前 operation 正在执行但尚未拿到这条 artifact lease，不能把自己
            // 当成 owner，否则每次重试都会自锁在 InFlight，尾项永远无法补位
            if (candidateId == normalizedOperationId) return@any false
            val snapshot = snapshots[candidateId]
            val headerState = headers[candidateId]?.state
            val explicitlyCancelled = candidateId in explicitlyCancelledOperationIds
            val ownsLease = snapshot != null &&
                snapshot.request.song.stableKey() == stableKey &&
                snapshot.request.artifactLeaseId == leaseId &&
                snapshot.state in liveOwnerStates
            val executing = DownloadExecutionHosts.default.isExecuting(candidateId)
            val enriching = assetEnrichmentCoordinator.isActive(candidateId)
            isLiveArtifactLeaseOwner(
                candidateOwnsLease = ownsLease,
                payloadReadable = snapshot != null,
                headerInLiveState = headerState != null && headerState in liveOwnerStates,
                executionActive = executing,
                enrichmentActive = enriching,
                explicitlyCancelled = explicitlyCancelled
            )
        }
    }

    internal fun requestManualRetryTransferBoost(request: DownloadExecutionRequest) {
        executionState.requestManualRetryTransferBoost(
            request.operationId,
            audioTransferPermits::promoteWaitingOperation
        )
    }
}
