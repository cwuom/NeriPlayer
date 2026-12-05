package moe.ouom.neriplayer.core.download.manager.runtime

import android.content.Context
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.artifact.*
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactState
import moe.ouom.neriplayer.core.download.enrichment.AssetEnrichmentCoordinator
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.METADATA_EMBEDDING_UNSUPPORTED_CONTAINER_ERROR
import moe.ouom.neriplayer.core.download.execution.persistence.PostCoreRecoveryReadStore
import moe.ouom.neriplayer.core.download.execution.persistence.PostCoreRetryRecord
import moe.ouom.neriplayer.core.download.execution.persistence.StateEntry
import moe.ouom.neriplayer.core.download.execution.retry.isRetryDeadlineReady
import moe.ouom.neriplayer.core.download.manager.admission.*
import moe.ouom.neriplayer.core.download.manager.batch.*
import moe.ouom.neriplayer.core.download.manager.batch.request.forgetPendingDownloadQueueEntriesForOperation
import moe.ouom.neriplayer.core.download.manager.catalog.*
import moe.ouom.neriplayer.core.download.manager.facade.*
import moe.ouom.neriplayer.core.download.manager.state.*
import moe.ouom.neriplayer.core.download.policy.*
import moe.ouom.neriplayer.core.player.download.*
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.execution.METADATA_ACTION_REQUIRED_OPERATION_STATE
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

internal const val POST_CORE_ENRICHMENT_RETRY_EXHAUSTED_ERROR =
    "POST_CORE_ENRICHMENT_RETRY_EXHAUSTED"

internal const val POST_CORE_ENRICHMENT_MAX_AUTO_RETRIES = 6

internal const val POST_CORE_RECOVERY_WINDOW_WAIT_MS = 125_000L

internal const val POST_CORE_RECOVERY_MAX_OPERATIONS = 32

internal const val POST_CORE_RECOVERY_MAX_WINDOWS = 4

internal val POST_CORE_DOWNLOAD_OPERATION_STATES = listOf(
    "CORE_COMMITTED",
    "ASSETS_ENRICHING",
    "DEGRADED_COMPLETE"
)

internal enum class PostCoreDownloadRecoveryResult {
    SETTLED,
    CONTINUE_SOON,
    RETRY,
    WAITING_NETWORK,
    BLOCKED
}

internal data class PostCoreDownloadRecoveryCandidate(
    val operationId: String,
    val state: String,
    val queueOrder: Int,
    val updatedAtMs: Long,
    val requiresWifiNetwork: Boolean,
    val nextRetryAtMs: Long? = null,
    val createdAtMs: Long = 0L
)

/** 先恢复旧失败，按持久队号收尾，更新进度和重试时间不能改变顺序 */
internal fun selectPostCoreDownloadRecoveryCandidates(
    candidates: Collection<PostCoreDownloadRecoveryCandidate>,
    capacity: Int,
    activeOperationIds: Set<String> = emptySet(),
    attemptedOperationIds: Set<String> = emptySet(),
    currentNetworkType: TrafficNetworkType?,
    mobileDataOverrideAllowed: Boolean,
    nowMs: Long = System.currentTimeMillis()
): List<PostCoreDownloadRecoveryCandidate> {
    val boundedCapacity = capacity.coerceAtLeast(0)
    if (boundedCapacity == 0 || currentNetworkType == null) return emptyList()
    val eligible = candidates
        .asSequence()
        .filter { candidate ->
            candidate.operationId !in activeOperationIds &&
                candidate.operationId !in attemptedOperationIds &&
                isPostCoreRecoveryNetworkEligible(
                    requiresWifiNetwork = candidate.requiresWifiNetwork,
                    currentNetworkType = currentNetworkType,
                    mobileDataOverrideAllowed = mobileDataOverrideAllowed
                )
        }
        .distinctBy(PostCoreDownloadRecoveryCandidate::operationId)
        .sortedWith(
            compareBy<PostCoreDownloadRecoveryCandidate> { it.state != "DEGRADED_COMPLETE" }
                .thenBy { it.queueOrder }
                .thenBy { it.createdAtMs }
                .thenBy { it.operationId }
        )
        .takeWhile { isRetryDeadlineReady(it.nextRetryAtMs, nowMs) }
        .take(boundedCapacity)
        .toList()
    return eligible
}

internal fun isPostCoreRecoveryNetworkEligible(
    requiresWifiNetwork: Boolean,
    currentNetworkType: TrafficNetworkType?,
    mobileDataOverrideAllowed: Boolean
): Boolean {
    if (currentNetworkType == null) return false
    return !requiresWifiNetwork ||
        currentNetworkType == TrafficNetworkType.WIFI ||
        mobileDataOverrideAllowed
}

internal fun resolvePostCoreRecoveryResult(
    classified: PostCoreDownloadRecoveryResult,
    initialOperationIds: Set<String>,
    remainingOperationIds: Set<String>
): PostCoreDownloadRecoveryResult {
    // Worker 运行期间会持续有新歌曲进入收尾，队列数量不下降不等于本窗口没有进展
    val completedInitialOperation = initialOperationIds.any { operationId ->
        operationId !in remainingOperationIds
    }
    return if (classified == PostCoreDownloadRecoveryResult.RETRY && completedInitialOperation) {
        PostCoreDownloadRecoveryResult.CONTINUE_SOON
    } else {
        classified
    }
}

/** 旧版本把写不了内嵌标签的下载停在 METADATA_ACTION_REQUIRED，现在收尾会以 sidecar 完成，需放回收尾队列 */
internal suspend fun reopenUnsupportedContainerMetadataActions(
    context: Context,
    database: NeriUserDataDatabase
): Int {
    val reopened = try {
        val operationIds = database.downloadOperationDao()
            .findOperationIdsByState(METADATA_ACTION_REQUIRED_OPERATION_STATE)
        DownloadExecutionRoomStore.readOperationHeaders(context, operationIds, database).values
            .filter { it.lastErrorCode == METADATA_EMBEDDING_UNSUPPORTED_CONTAINER_ERROR }
            .count { header ->
                DownloadExecutionRoomStore.updateState(
                    context, header.operationId, "ASSETS_ENRICHING", database = database
                )
            }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        NPLogger.w(TAG, "重新打开等待元信息处理的旧下载失败，保留下次恢复: ${error.message}", error)
        0
    }
    if (reopened > 0) NPLogger.i(TAG, "已重新打开写不了内嵌标签的旧下载收尾: count=$reopened")
    return reopened
}

internal class DownloadPostCoreRecovery(
    private val admission: DownloadAdmission,
    private val assetEnrichmentCoordinator: AssetEnrichmentCoordinator,
    private val executionState: DownloadExecutionState,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val networkPolicy: DownloadNetworkPolicyState,
    private val downloadPostCoreOperationRecovery: DownloadPostCoreOperationRecovery,
    private val downloadTaskPresentationUpdates: DownloadTaskPresentationUpdates
) {
    internal suspend fun recoverPostCoreDownloadsForWorkerImpl(
        context: Context,
        expectedAdmissionTicket: Long? = null
    ): PostCoreDownloadRecoveryResult = try {
        recoverPostCoreDownloadsWindow(context, expectedAdmissionTicket)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Throwable) {
        NPLogger.w(TAG, "读取持久收尾队列失败，保留下一次 Worker 重试: ${error.message}", error)
        PostCoreDownloadRecoveryResult.BLOCKED
    }

    private suspend fun recoverPostCoreDownloadsWindow(
        context: Context,
        expectedAdmissionTicket: Long?
    ): PostCoreDownloadRecoveryResult {
        val appContext = context.applicationContext
        val admissionTicket = expectedAdmissionTicket ?: admission.openDownloadAdmissionTicketOrNull(appContext)
            ?: return PostCoreDownloadRecoveryResult.BLOCKED
        if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
            return PostCoreDownloadRecoveryResult.BLOCKED
        }
        val attemptedOperationIds = linkedSetOf<String>()
        var completedWindows = 0
        val observedOperationIds = linkedSetOf<String>()
        val database = NeriUserDataDatabase.getInstance(appContext)
        reopenUnsupportedContainerMetadataActions(appContext, database)
        suspend fun result(): PostCoreDownloadRecoveryResult =
            readPostCoreRecoveryWindowResult(appContext, database, observedOperationIds)

        suspend fun awaitActiveEnrichment(): Boolean {
            val activeIds = assetEnrichmentCoordinator.activeOperationIds()
            if (activeIds.isEmpty()) return false
            val activeEntries = DownloadExecutionRoomStore.readPostCoreRecoveryEntries(appContext, activeIds)
            observedOperationIds += activeEntries.map { it.request.operationId }
            val settledIds = assetEnrichmentCoordinator.awaitAnyCompletion(
                operationIds = activeIds,
                timeoutMs = POST_CORE_RECOVERY_WINDOW_WAIT_MS
            )
            if (settledIds.isEmpty()) return false
            attemptedOperationIds += settledIds
            settlePostCoreRecoveryAttempts(
                context = appContext,
                entries = activeEntries.filter { it.request.operationId in settledIds },
                admissionTicket = admissionTicket
            )
            completedWindows++
            return true
        }

        while (
            completedWindows < POST_CORE_RECOVERY_MAX_WINDOWS &&
                attemptedOperationIds.size < POST_CORE_RECOVERY_MAX_OPERATIONS
        ) {
            if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                return PostCoreDownloadRecoveryResult.BLOCKED
            }
            // 先让旧恢复任务使用空位，持续进入的新歌不能成为整个恢复窗口的屏障
            val availableCapacity = minOf(
                assetEnrichmentCoordinator.availableCapacity(),
                POST_CORE_RECOVERY_MAX_OPERATIONS - attemptedOperationIds.size
            )
            if (availableCapacity <= 0) {
                if (!awaitActiveEnrichment()) return PostCoreDownloadRecoveryResult.RETRY
                continue
            }

            val currentNetworkType = appContext.currentDownloadNetworkTypeOrNull()
                ?: return result()
            val selectedHeaders = PostCoreRecoveryReadStore.select(
                database = database,
                capacity = availableCapacity,
                excluded = attemptedOperationIds + assetEnrichmentCoordinator.activeOperationIds(),
                allowWifi = currentNetworkType == TrafficNetworkType.WIFI || networkPolicy.mobileDataOverrideAllowed,
                isExecuting = DownloadExecutionHosts.default::isExecuting
            )
            if (selectedHeaders.isEmpty()) {
                if (awaitActiveEnrichment()) continue
                return result()
            }
            val selectedCandidates = selectedHeaders
            observedOperationIds += selectedHeaders.map { it.operationId }
            val entriesByOperationId = DownloadExecutionRoomStore.readPostCoreRecoveryEntries(
                appContext, selectedHeaders.map { it.operationId }
            ).associateBy { it.request.operationId }
            val dispatchedEntries = mutableListOf<StateEntry>()
            selectedCandidates.forEach { candidate ->
                attemptedOperationIds += candidate.operationId
                if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                    return PostCoreDownloadRecoveryResult.BLOCKED
                }
                val entry = entriesByOperationId[candidate.operationId] ?: return@forEach
                if (entry.updatedAtMs != candidate.updatedAtMs ||
                    !isPostCoreRecoveryNetworkEligible(
                        entry.request.requiresWifiNetwork,
                        appContext.currentDownloadNetworkTypeOrNull(),
                        networkPolicy.mobileDataOverrideAllowed
                    )) return@forEach
                dispatchedEntries += entry
                try {
                    downloadPostCoreOperationRecovery.recoverPostCoreDownloadOperation(
                        context = appContext,
                        song = entry.request.song,
                        operationId = entry.request.operationId,
                        expectedAttemptId = entry.request.attemptId,
                        admissionTicket = admissionTicket
                    )
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Throwable) {
                    NPLogger.w(
                        TAG,
                        "持久收尾 Worker 恢复单曲失败，保留 operation 等待后续窗口: " +
                            "operationId=${entry.request.operationId}, error=${error.message}",
                        error
                    )
                }
            }

            val selectedActiveIds = assetEnrichmentCoordinator.activeOperationIds()
                .intersect(selectedCandidates.mapTo(linkedSetOf()) { it.operationId })
            if (selectedActiveIds.isNotEmpty()) {
                val settled = assetEnrichmentCoordinator.awaitCompletion(
                    operationIds = selectedActiveIds,
                    timeoutMs = POST_CORE_RECOVERY_WINDOW_WAIT_MS
                )
                if (!settled) return PostCoreDownloadRecoveryResult.RETRY
            }
            settlePostCoreRecoveryAttempts(
                context = appContext,
                entries = dispatchedEntries,
                admissionTicket = admissionTicket
            )
            completedWindows++
        }

        return result()
    }

    private suspend fun settlePostCoreRecoveryAttempts(
        context: Context,
        entries: Collection<StateEntry>,
        admissionTicket: Long
    ) {
        val currentEntries = DownloadExecutionRoomStore.readPostCoreRecoveryEntries(context, entries.map { it.request.operationId })
            .associateBy { entry -> entry.request.operationId }
        entries.forEach { attemptedEntry ->
            if (!admission.isDownloadAdmissionTicketCurrent(context, admissionTicket)) return
            val operationId = attemptedEntry.request.operationId
            val currentEntry = currentEntries[operationId] ?: return@forEach
            if (currentEntry.request.attemptId != attemptedEntry.request.attemptId ||
                currentEntry.request.artifactLeaseId != attemptedEntry.request.artifactLeaseId) return@forEach
            if (!isPostCoreRecoveryNetworkEligible(
                    requiresWifiNetwork = currentEntry.request.requiresWifiNetwork,
                    currentNetworkType = context.currentDownloadNetworkTypeOrNull(),
                    mobileDataOverrideAllowed = networkPolicy.mobileDataOverrideAllowed
                )
            ) {
                // 断网和 Wi-Fi 策略等待不消耗资产失败次数
                downloadTaskPresentationUpdates.updateTaskStatusImpl(
                    songKey = currentEntry.request.song.stableKey(),
                    status = DownloadStatus.WAITING_NETWORK,
                    expectedAttemptId = currentEntry.request.attemptId,
                    settleBatchPresentation = false,
                    operationId = operationId
                )
                return@forEach
            }
            val retryRecord = DownloadExecutionRoomStore.recordPostCoreRetryFailure(
                context = context,
                operationId = operationId,
                stableKey = currentEntry.request.song.stableKey(),
                expectedAttemptId = currentEntry.request.attemptId,
                errorCode = currentEntry.lastErrorCode ?: "POST_CORE_RECOVERY_NO_PROGRESS"
            ) ?: return@forEach
            if (retryRecord.retryCount < POST_CORE_ENRICHMENT_MAX_AUTO_RETRIES) {
                downloadTaskPresentationUpdates.updateTaskStatusImpl(
                    songKey = currentEntry.request.song.stableKey(),
                    status = DownloadStatus.QUEUED,
                    expectedAttemptId = currentEntry.request.attemptId,
                    settleBatchPresentation = false,
                    operationId = operationId
                )
                downloadTaskPresentationUpdates.publishDownloadStage(
                    song = currentEntry.request.song,
                    stage = DownloadStage.WAITING_RETRY,
                    operationId = operationId,
                    attemptId = currentEntry.request.attemptId
                )
                return@forEach
            }
            settleExhaustedPostCoreRecovery(
                context = context,
                entry = currentEntry,
                retryRecord = retryRecord,
                admissionTicket = admissionTicket
            )
        }
    }

    private suspend fun settleExhaustedPostCoreRecovery(
        context: Context,
        entry: StateEntry,
        retryRecord: PostCoreRetryRecord,
        admissionTicket: Long
    ) {
        if (!admission.isDownloadAdmissionTicketCurrent(context, admissionTicket)) return
        val request = entry.request
        val song = request.song
        val songKey = song.stableKey()
        val durableLeaseId = request.artifactLeaseId.trim().takeIf(String::isNotBlank)
        val currentLeaseIds = managedDownloadArtifactCoordinator.currentLeaseIdsAnyRoot(
            context = context,
            song = song
        )
        val hasNewerArtifactLease = currentLeaseIds.any { leaseId -> leaseId != durableLeaseId }
        if (hasNewerArtifactLease) {
            NPLogger.w(
                TAG,
                "收尾重试耗尽时发现新 artifact lease，仅终止旧 operation: " +
                    "operationId=${request.operationId}, leases=${currentLeaseIds.size}"
            )
        }
        if (
            !hasNewerArtifactLease &&
            durableLeaseId != null &&
                currentLeaseIds.isNotEmpty() &&
                !managedDownloadArtifactCoordinator.settleLeaseAnyRoot(
                    context = context,
                    song = song,
                    expectedLeaseId = durableLeaseId,
                    requestedState = ManagedDownloadArtifactState.FAILED_RETRYABLE,
                    errorCode = POST_CORE_ENRICHMENT_RETRY_EXHAUSTED_ERROR
                )
        ) {
            NPLogger.w(
                TAG,
                "收尾重试耗尽但 artifact lease 未释放，保留恢复状态: " +
                    "operationId=${request.operationId}"
            )
            return
        }
        val terminalPersisted = DownloadExecutionRoomStore.markPostCoreRetryExhausted(
            context = context,
            operationId = request.operationId,
            stableKey = songKey,
            expectedAttemptId = request.attemptId,
            minimumRetryCount = POST_CORE_ENRICHMENT_MAX_AUTO_RETRIES,
            errorCode = POST_CORE_ENRICHMENT_RETRY_EXHAUSTED_ERROR
        )
        if (!terminalPersisted) return

        durableLeaseId?.let { leaseId -> executionState.releaseArtifactLease(songKey, leaseId) }
        forgetPendingDownloadQueueEntriesForOperation(
            context = context,
            songKey = songKey,
            operationId = request.operationId
        )
        downloadTaskPresentationUpdates.updateTaskStatusImpl(
            songKey = songKey,
            status = DownloadStatus.FAILED,
            expectedAttemptId = request.attemptId,
            operationId = request.operationId
        )
        NPLogger.w(
            TAG,
            "下载收尾连续失败，已停止自动重试并保留 core 音频供手动重试: " +
                "song=${song.name}, operationId=${request.operationId}, " +
                "attempts=${retryRecord.retryCount}"
        )
    }

    private suspend fun readPostCoreRecoveryWindowResult(
        appContext: Context,
        database: NeriUserDataDatabase,
        observedOperationIds: Set<String>
    ): PostCoreDownloadRecoveryResult {
        val dao = database.downloadOperationDao()
        if (!dao.hasPostCoreBacklog(POST_CORE_DOWNLOAD_OPERATION_STATES)) return PostCoreDownloadRecoveryResult.SETTLED
        val network = appContext.currentDownloadNetworkTypeOrNull()
        if (network == null || (network != TrafficNetworkType.WIFI &&
                !networkPolicy.mobileDataOverrideAllowed && !dao.hasMobilePostCoreBacklog(POST_CORE_DOWNLOAD_OPERATION_STATES))) {
            return PostCoreDownloadRecoveryResult.WAITING_NETWORK
        }
        val remaining = DownloadExecutionRoomStore.readOperationHeaders(appContext, observedOperationIds)
            .values.filter { it.state in POST_CORE_DOWNLOAD_OPERATION_STATES && !it.stopRequestedByUser }
            .mapTo(linkedSetOf()) { it.operationId }
        return resolvePostCoreRecoveryResult(PostCoreDownloadRecoveryResult.RETRY, observedOperationIds, remaining)
    }
}
