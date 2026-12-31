package moe.ouom.neriplayer.core.download.manager.batch

import moe.ouom.neriplayer.core.download.manager.batch.prepare.DownloadBatchPreparation
import moe.ouom.neriplayer.core.download.manager.batch.recovery.DownloadBatchFinalizationLookup
import moe.ouom.neriplayer.core.download.manager.batch.recovery.DownloadBatchHostScheduling
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.time.elapsedMillisSince
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StagedPendingDownloadQueue
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogIndex
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.DIRECT_CACHED_COMPLETION_SOURCE_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchIdentity
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.HOST_ADMISSION_HANDOFF_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.IN_FLIGHT_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.REUSABLE_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.admission.isDownloadClearFenceActive
import moe.ouom.neriplayer.core.download.manager.admission.resolveOperationRequestsForBatchBinding
import moe.ouom.neriplayer.core.download.manager.batch.cancellation.DownloadCancellationRecovery
import moe.ouom.neriplayer.core.download.manager.batch.request.DownloadBatchRequests
import moe.ouom.neriplayer.core.download.manager.batch.request.forgetPendingDownloadQueueEntriesForOperation
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogDeletion
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadDeleteWaitingTasks
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.runtime.settleAlreadyDownloadedOperation
import moe.ouom.neriplayer.core.download.manager.state.DownloadBatchPresentationRegistry
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.manager.state.DownloadNetworkPolicyState
import moe.ouom.neriplayer.core.download.policy.shouldDeferQueuedDownloadStartForNetwork
import moe.ouom.neriplayer.core.download.presentation.selectBatchDownloadCandidates
import moe.ouom.neriplayer.core.download.quality.DownloadQualityChoice
import moe.ouom.neriplayer.core.download.quality.DownloadQualityQuestions
import moe.ouom.neriplayer.core.download.quality.chosen
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceLookup
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.server.isServerRadio
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

private class BatchDownloadStartupSelection(
    val appContext: Context,
    var requestedSongs: List<SongItem>,
    var requestedSongKeys: Set<String>,
    val batchPresentationId: Long,
    private val startupStartedAtNs: Long,
    val skipTrafficRiskPrompt: Boolean,
    val cleanupBeforeStart: Boolean,
    val deferForNetworkPolicy: Boolean,
    val userInitiated: Boolean,
    val onStarted: () -> Unit,
    val quality: DownloadQualityChoice
) {
    fun logStartupPhase(phase: String, count: Int) {
        val elapsedMs = elapsedMillisSince(startupStartedAtNs).coerceAtLeast(0L)
        NPLogger.d(
            TAG,
            "批量下载阶段: presentationId=$batchPresentationId, phase=$phase, " +
                "elapsedMs=$elapsedMs, count=$count"
        )
    }
}

private class BatchDownloadStartupPreflight(
    val initialDownloadLibrarySnapshot: DownloadLibrarySnapshot?,
    val batchCompletionCatalogIndex: DownloadedSongCatalogIndex,
    val preflightProbe: BatchDownloadPreflightProbe,
    val strictlyCompletedSongKeys: Set<String>,
    var initiallyCompletedSongKeys: Set<String>
) {
    var preparedSnapshot: DownloadBatchSnapshotSelection? = null
    var durableBatchIdentity: DownloadBatchIdentity? = null
    var trafficRiskConfirmationRequested = false
    var requiresWifiNetwork = true
    var existingRequestsToRecover = emptyList<DownloadExecutionRequest>()
}

private class AdmittedBatchCandidates(
    val songs: List<SongItem>,
    val songKeys: Set<String>,
    val inFlightSongKeys: Set<String>
)

private class BatchQueueStageCandidates(
    val songs: List<SongItem>,
    val inFlightSongKeys: Set<String>
)

internal class DownloadBatchStartup(
    private val admission: DownloadAdmission,
    private val batchPresentation: DownloadBatchPresentation,
    private val batchPresentations: DownloadBatchPresentationRegistry,
    private val batchRequests: DownloadBatchRequests,
    private val cancellationRecovery: DownloadCancellationRecovery,
    private val catalogDeletion: DownloadCatalogDeletion,
    private val catalogPublication: DownloadCatalogPublication,
    private val deleteWaitingTasks: DownloadDeleteWaitingTasks,
    private val downloadCancellation: DownloadCancellationState,
    private val networkPolicy: DownloadNetworkPolicyState,
    private val scheduling: DownloadScheduling,
    private val scope: CoroutineScope,
    private val taskStore: DownloadTaskStore,
    private val downloadBatchHostScheduling: DownloadBatchHostScheduling,
    private val downloadBatchFinalizationLookup: DownloadBatchFinalizationLookup,
    private val downloadBatchPreparation: DownloadBatchPreparation,
    private val batchDownloadStartupGate: BatchDownloadStartupGate
) {
    /** [onStarted] 在批次真的建好以后调用，不在主线程上。用户没有同意用流量或请求已经过期时不调用 */
    internal fun startBatchDownload(
        context: Context,
        songs: List<SongItem>,
        skipTrafficRiskPrompt: Boolean,
        cleanupBeforeStart: Boolean = true,
        deferForNetworkPolicy: Boolean = false,
        userInitiated: Boolean = true,
        requestedAdmissionTicket: Long? = null,
        awaitAdmissionWhenUnavailable: Boolean = true,
        onStarted: () -> Unit = {},
        quality: DownloadQualityChoice = DownloadQualityChoice.FromSettings
    ): Job? {
        if (songs.isEmpty()) return null

        val startupStartedAtNs = System.nanoTime()
        val appContext = context.applicationContext
        val requestedSongs = songs.filterNot { it.isServerRadio() || LocalSongSupport.isLocalSong(it, appContext) }
            .distinctBy(SongItem::stableKey)
        if (requestedSongs.isEmpty()) {
            return null
        }
        val requestedSongKeys = requestedSongs.mapTo(linkedSetOf()) { song ->
            song.stableKey()
        }
        // 先分配 UI id，但不发布卡片。批次和成员必须先在同一条 Room 事务中落盘，避免出现只有内存总数的短暂批次
        val batchPresentationId = batchPresentations.nextPresentationId()
        val selection = BatchDownloadStartupSelection(
            appContext = appContext,
            requestedSongs = requestedSongs,
            requestedSongKeys = requestedSongKeys,
            batchPresentationId = batchPresentationId,
            startupStartedAtNs = startupStartedAtNs,
            skipTrafficRiskPrompt = skipTrafficRiskPrompt,
            cleanupBeforeStart = cleanupBeforeStart,
            deferForNetworkPolicy = deferForNetworkPolicy,
            userInitiated = userInitiated,
            onStarted = onStarted,
            quality = quality
        )
        selection.logStartupPhase("requested", requestedSongs.size)
        // 在等待其它批次准备前固定票据，避免旧请求跨过一次清空后获取新代次
        val capturedAdmissionTicket = requestedAdmissionTicket
            ?: admission.openDownloadAdmissionTicketForStableKeysOrNull(
                context = appContext,
                stableKeys = requestedSongKeys
            )
        val startupJob = batchDownloadStartupGate.launchBatchDownloadStartup(
            scope = scope,
            beforeStartup = {
                admitBatchDownloadStartup(selection, capturedAdmissionTicket, awaitAdmissionWhenUnavailable)
            }
        ) { admissionTicket ->
            prepareBatchDownloadStartup(selection, admissionTicket)
        }
        downloadBatchHostScheduling.registerActiveBatchDownloadJob(startupJob)
        return startupJob
    }

    private suspend fun admitBatchDownloadStartup(
        selection: BatchDownloadStartupSelection,
        capturedAdmissionTicket: Long?,
        awaitAdmissionWhenUnavailable: Boolean
    ): Long? {
        val clearBlockedSongs = selection.requestedSongs.filter { song ->
            isDownloadClearFenceActive(selection.appContext, stableKey = song.stableKey())
        }
        val deletionSettled = if (clearBlockedSongs.isEmpty()) {
            catalogDeletion.awaitDownloadedSongDeletion(selection.requestedSongKeys)
        } else {
            true
        }
        if (!deletionSettled) {
            if (DownloadQualityQuestions.ask(selection.appContext, selection.requestedSongs, isBatch = true, selection.quality, selection.onStarted)) return null
            val networkType = selection.appContext.currentDownloadNetworkTypeOrNull()
            if (capturedAdmissionTicket != null &&
                admission.isDownloadAdmissionTicketCurrentForStableKeys(
                    context = selection.appContext,
                    admissionTicket = capturedAdmissionTicket,
                    stableKeys = selection.requestedSongKeys
                ) && downloadBatchHostScheduling.maybeRequestTrafficRiskDownloadConfirmation(
                    context = selection.appContext,
                    songs = selection.requestedSongs,
                    isBatch = true,
                    skipTrafficRiskPrompt = selection.skipTrafficRiskPrompt,
                    networkType = networkType,
                    onStarted = selection.onStarted,
                    quality = selection.quality.chosen
                )
            ) {
                return null
            }
            val deferred = deleteWaitingTasks.deferDownloadForDeleteCleanup(
                context = selection.appContext,
                songs = selection.requestedSongs,
                userInitiated = selection.userInitiated,
                admissionTicket = capturedAdmissionTicket,
                batchPresentationId = selection.batchPresentationId,
                requiresWifiNetworkOverride = !selection.userInitiated ||
                    networkType == null || networkType == TrafficNetworkType.WIFI,
                chosenAudioQuality = selection.quality.chosen
            )
            if (!deferred) {
                if (selection.batchPresentationId != 0L) {
                    batchPresentations.clearBatchDownloadPresentation(selection.batchPresentationId)
                }
                NPLogger.d(
                    TAG,
                    "删除清理等待意图已过期，放弃批量下载请求: " +
                        "requested=${selection.requestedSongs.size}"
                )
            } else {
                deleteWaitingTasks.scheduleDeleteCleanupRetry(
                    context = selection.appContext,
                    songKeys = selection.requestedSongKeys,
                    admissionTicket = capturedAdmissionTicket
                )
                selection.onStarted()
            }
            return null
        }
        return capturedAdmissionTicket
            ?: if (awaitAdmissionWhenUnavailable) {
                admission.awaitDownloadAdmissionTicketForStableKeys(
                    context = selection.appContext,
                    stableKeys = selection.requestedSongKeys
                )
            } else {
                NPLogger.d(
                    TAG,
                    "清空期间跳过无票据批量下载请求: requested=${selection.requestedSongs.size}"
                )
                null
            }
    }

    private suspend fun prepareBatchDownloadStartup(
        selection: BatchDownloadStartupSelection,
        admissionTicket: Long
    ) {
        if (!admission.isDownloadAdmissionTicketCurrentForStableKeys(
                context = selection.appContext,
                admissionTicket = admissionTicket,
                stableKeys = selection.requestedSongKeys
            )
        ) {
            return
        }
        val preflight = preflightBatchDownloadStartup(selection)
        // 只为还没下好的歌问。问过就先放下，回答以后带着选好的音质重新开始
        val missingSongs = selection.requestedSongs.filterNot { it.stableKey() in preflight.initiallyCompletedSongKeys }
        if (DownloadQualityQuestions.ask(selection.appContext, missingSongs, isBatch = true, selection.quality, selection.onStarted)) return
        val batchCreated = admission.admitDownloadMutationForStableKeys(
            context = selection.appContext,
            admissionTicket = admissionTicket,
            stableKeys = selection.requestedSongKeys
        ) { admittedSongKeys ->
            prepareDurableBatchSnapshot(selection, preflight, admittedSongKeys)
        }
        if (preflight.trafficRiskConfirmationRequested) {
            return
        }
        if (!batchCreated || preflight.preparedSnapshot == null) {
            NPLogger.w(
                TAG,
                "持久批次创建失败，不发布只有内存的批次卡: requested=${selection.requestedSongs.size}"
            )
            return
        }
        selection.logStartupPhase("durable_batch_ready", selection.requestedSongs.size)
        selection.onStarted()
        val reusedRequests = checkNotNull(preflight.preparedSnapshot).reusedRequests
        downloadBatchHostScheduling.resumeOwnedBatchDownloadRequests(
            context = selection.appContext,
            requests = reusedRequests,
            admissionTicket = admissionTicket,
            userInitiated = selection.userInitiated,
            requiresWifiNetwork = preflight.requiresWifiNetwork
        )
        if (selection.requestedSongs.isEmpty()) {
            selection.logStartupPhase("preflight_done", 0)
            selection.logStartupPhase("durable_queue_ready", reusedRequests.size)
            return
        }
        admitBatchQueueStaging(selection, preflight, admissionTicket)
    }

    private suspend fun preflightBatchDownloadStartup(
        selection: BatchDownloadStartupSelection
    ): BatchDownloadStartupPreflight {
        val initialDownloadLibrarySnapshot = ManagedDownloadStorage
            .cachedDownloadLibrarySnapshot(
                context = selection.appContext,
                restorePersisted = true
            )
        val batchCompletionCatalogIndex = downloadBatchFinalizationLookup.loadBatchCompletionCatalogIndex(selection.appContext)
        val preflightProbe = BatchDownloadPreflightProbe { reference ->
            ManagedDownloadReferenceLookup.inspectWithSize(selection.appContext, reference)
        }
        val strictlyCompletedSongKeys = batchPresentation.findStrictlyCompletedBatchSongKeys(
            songs = selection.requestedSongs,
            snapshot = initialDownloadLibrarySnapshot
        )
        selection.logStartupPhase("snapshot_preflight_done", strictlyCompletedSongKeys.size)
        // 清单索引通常先于 SAF 全量快照恢复。对索引命中的正式引用做有界
        // Present 校验，避免第二次全选在 snapshot=false 时重新创建整批 operation
        // （完整目录对账仍在后台继续，未知条目绝不乐观跳过）
        val initiallyCompletedSongKeys = strictlyCompletedSongKeys +
            batchPresentation.findFastCompletedBatchSongKeys(
                context = selection.appContext,
                songs = selection.requestedSongs,
                alreadyCompletedSongKeys = strictlyCompletedSongKeys,
                catalogIndex = batchCompletionCatalogIndex,
                preflightProbe = preflightProbe
            )
        return BatchDownloadStartupPreflight(
            initialDownloadLibrarySnapshot,
            batchCompletionCatalogIndex,
            preflightProbe,
            strictlyCompletedSongKeys,
            initiallyCompletedSongKeys
        )
    }

    private suspend fun prepareDurableBatchSnapshot(
        selection: BatchDownloadStartupSelection,
        preflight: BatchDownloadStartupPreflight,
        admittedSongKeys: Set<String>
    ) {
        val admittedSongs = selection.requestedSongs.filter { song ->
            song.stableKey() in admittedSongKeys &&
                song.stableKey() !in preflight.initiallyCompletedSongKeys
        }
        // 确认前不能落盘或恢复旧任务，否则取消后重启仍会恢复这次批次
        val networkType = selection.appContext.currentDownloadNetworkTypeOrNull()
        preflight.trafficRiskConfirmationRequested = downloadBatchHostScheduling.maybeRequestTrafficRiskDownloadConfirmation(
            context = selection.appContext,
            songs = admittedSongs,
            isBatch = true,
            skipTrafficRiskPrompt = selection.skipTrafficRiskPrompt,
            networkType = networkType,
            onStarted = selection.onStarted,
            quality = selection.quality.chosen
        )
        if (preflight.trafficRiskConfirmationRequested) {
            return
        }
        // 准备期间切到移动网络时，仍保留本次准入的 WIFI 限制
        preflight.requiresWifiNetwork = !selection.userInitiated ||
            networkType == null || networkType == TrafficNetworkType.WIFI
        // 显式恢复可能释放旧 owner，必须在新批次归属查询前完成
        if (selection.userInitiated && !cancellationRecovery.clearSongCancellationForFreshStart(
                context = selection.appContext,
                songKeys = admittedSongs.map(SongItem::stableKey)
            )
        ) {
            return
        }
        preflight.preparedSnapshot = batchPresentation.ensureDurableBatchSnapshot(
            context = selection.appContext,
            presentationId = selection.batchPresentationId,
            songs = selection.requestedSongs,
            initiallyCompletedSongKeys = preflight.initiallyCompletedSongKeys,
            excludedOperationIds = selection.requestedSongKeys.flatMap { key ->
                downloadCancellation.operationIdsOrEmpty(key)
            }.toSet(),
            chosenAudioQuality = selection.quality.chosen
        )
        val prepared = preflight.preparedSnapshot ?: return
        preflight.durableBatchIdentity = prepared.identity
        selection.requestedSongs = prepared.songs
        selection.requestedSongKeys = selection.requestedSongs.mapTo(linkedSetOf(), SongItem::stableKey)
        preflight.initiallyCompletedSongKeys = preflight.initiallyCompletedSongKeys.intersect(selection.requestedSongKeys)
        if (preflight.durableBatchIdentity != null) {
            batchPresentation.beginBatchDownloadPresentation(
                songs = selection.requestedSongs,
                batchId = selection.batchPresentationId
            )
            batchPresentation.seedInitialBatchDownloadPresentation(
                context = selection.appContext,
                batchId = selection.batchPresentationId,
                songs = selection.requestedSongs,
                // 同一启动已校验这个快照，发布进度无需再次遍历文件名候选
                knownCompletedSongKeys = preflight.initiallyCompletedSongKeys
            )
        }
    }

    private suspend fun admitBatchQueueStaging(
        selection: BatchDownloadStartupSelection,
        preflight: BatchDownloadStartupPreflight,
        admissionTicket: Long
    ) {
        val admitted = admission.admitDownloadMutationForStableKeys(
            context = selection.appContext,
            admissionTicket = admissionTicket,
            stableKeys = selection.requestedSongKeys
        ) { admittedSongKeys ->
            stageAdmittedBatchSongs(selection, preflight, admittedSongKeys, admissionTicket)
        }
        if (admitted) {
            downloadBatchHostScheduling.recoverInFlightDownloadOperations(
                context = selection.appContext,
                requests = preflight.existingRequestsToRecover,
                admissionTicket = admissionTicket
            )
        }
        if (!admitted) {
            NPLogger.d(
                TAG,
                "清空任务已使批量下载请求过期: requested=${selection.requestedSongs.size}"
            )
            if (selection.batchPresentationId != 0L) {
                batchPresentations.clearBatchDownloadPresentation(selection.batchPresentationId)
            }
        }
    }

    private suspend fun stageAdmittedBatchSongs(
        selection: BatchDownloadStartupSelection,
        preflight: BatchDownloadStartupPreflight,
        admittedSongKeys: Set<String>,
        admissionTicket: Long
    ) {
        val admittedSongs = selection.requestedSongs.filter { song ->
            song.stableKey() in admittedSongKeys &&
                song.stableKey() !in preflight.initiallyCompletedSongKeys
        }
        val rejectedSongKeys = selection.requestedSongKeys - admittedSongKeys
        if (rejectedSongKeys.isNotEmpty()) {
            batchPresentation.cancelBatchDownloadPresentationMembers(
                batchId = selection.batchPresentationId,
                songKeys = rejectedSongKeys,
                identity = checkNotNull(preflight.durableBatchIdentity)
            )
        }
        val initiallyCompletedAdmittedKeys = admittedSongKeys
            .intersect(preflight.initiallyCompletedSongKeys)
        if (initiallyCompletedAdmittedKeys.isNotEmpty()) {
            // 旧 operation 可能仍留在 QUEUED/RETRYABLE/RUNNING；已确认
            // 音频的批次成员先固定为完成，再让 operation 自身做幂等终态收口
            DownloadExecutionRoomStore.markInitialBatchMembersCompleted(
                context = selection.appContext,
                identity = checkNotNull(preflight.durableBatchIdentity),
                stableKeys = initiallyCompletedAdmittedKeys
            )
            val oldRequests = DownloadExecutionRoomStore
                .findReadableOperationsBySongKeys(
                    context = selection.appContext,
                    songKeys = initiallyCompletedAdmittedKeys,
                    states = HOST_ADMISSION_HANDOFF_STATES +
                        listOf(WAITING_STORAGE_MUTATION_OPERATION_STATE),
                    excludeUserStoppedOperations = true
                )
            oldRequests.values.forEach { request ->
                val settled = settleAlreadyDownloadedOperation(
                    context = selection.appContext,
                    song = request.song,
                    operationId = request.operationId,
                    expectedAttemptId = request.attemptId,
                    reason = "BATCH_PREFLIGHT_ALREADY_PRESENT"
                )
                if (settled) {
                    taskStore.removeDownloadTask(
                        songKey = request.song.stableKey(),
                        expectedAttemptId = request.attemptId
                    )
                    forgetPendingDownloadQueueEntriesForOperation(
                        context = selection.appContext,
                        songKey = request.song.stableKey(),
                        operationId = request.operationId
                    )
                }
            }
        }
        if (admittedSongs.isEmpty()) {
            selection.logStartupPhase("preflight_done", preflight.initiallyCompletedSongKeys.size)
            batchPresentation.scheduleCompletedBatchDownloadPresentationRemoval(selection.batchPresentationId)
            NPLogger.d(
                TAG,
                "批量下载选择全部命中已完成音频，跳过建队: " +
                    "requested=${selection.requestedSongs.size}, " +
                    "completed=${initiallyCompletedAdmittedKeys.size}"
            )
            return
        }
        val candidates = findAdmittedBatchCandidates(selection, preflight, admittedSongKeys, admittedSongs)
            ?: return
        val stageCandidates = findBatchStageCandidatesAfterCancellation(selection, preflight, candidates)
            ?: return
        val songsToStage = settlePreviouslyCompletedBatchSongs(selection, preflight, stageCandidates.songs)
            ?: return
        val stagedQueue = stageNewBatchOperations(selection, preflight, songsToStage)
        scheduleStagedBatchOperations(
            selection, preflight, admissionTicket, songsToStage, candidates.inFlightSongKeys,
            stageCandidates.inFlightSongKeys, stagedQueue
        )
    }

    private suspend fun findAdmittedBatchCandidates(
        selection: BatchDownloadStartupSelection,
        preflight: BatchDownloadStartupPreflight,
        admittedSongKeys: Set<String>,
        admittedSongs: List<SongItem>
    ): AdmittedBatchCandidates? {
        val inFlightOperationsBySongKey =
            DownloadExecutionRoomStore.findReadableOperationsBySongKeys(
                context = selection.appContext,
                songKeys = admittedSongs.map(SongItem::stableKey),
                states = IN_FLIGHT_OPERATION_STATES,
                excludeUserStoppedOperations = true,
                excludedOperationIds = admittedSongs
                    .flatMap { song ->
                        downloadCancellation.operationIdsOrEmpty(song.stableKey())
                    }
                    .toSet()
            )
        val inFlightOperationRequests = admission.promoteUserInitiatedInFlightRequests(
            context = selection.appContext,
            requests = admittedSongs.mapNotNull { song ->
                val songKey = song.stableKey()
                inFlightOperationsBySongKey[songKey]
                    ?.takeIf { request -> request.song.stableKey() == songKey }
            },
            userInitiated = selection.userInitiated,
            requiresWifiNetwork = preflight.requiresWifiNetwork
        )
        val inFlightOperationSongKeys = inFlightOperationRequests
            .mapTo(linkedSetOf()) { request -> request.song.stableKey() }
        preflight.existingRequestsToRecover = inFlightOperationRequests.filter { request ->
            !DownloadExecutionHosts.default.isExecuting(request.operationId)
        }
        DownloadExecutionRoomStore.attachBatchIdentity(
            context = selection.appContext,
            identity = checkNotNull(preflight.durableBatchIdentity),
            requests = inFlightOperationRequests
        )
        batchPresentation.bindBatchDownloadPresentationAttempts(
            batchId = selection.batchPresentationId,
            attemptIdsBySongKey = taskStore.currentTasks()
                .asSequence()
                .filter { task -> task.song.stableKey() in admittedSongKeys }
                .associate { task -> task.song.stableKey() to task.attemptId },
            operationIdsBySongKey = inFlightOperationRequests.associate { request ->
                request.song.stableKey() to request.operationId
            }
        )
        val candidateSongs = selectBatchDownloadCandidates(
            songs = admittedSongs,
            inFlightSongKeys = inFlightOperationSongKeys
        )
        if (candidateSongs.isEmpty()) {
            NPLogger.d(
                TAG,
                "批量下载请求已有持久化运行 operation，准备恢复交接: " +
                    "requested=${selection.requestedSongs.size}, " +
                    "recoveryCandidates=${preflight.existingRequestsToRecover.size}"
            )
            if (inFlightOperationSongKeys.isEmpty()) {
                batchPresentations.clearBatchDownloadPresentation(selection.batchPresentationId)
            }
            return null
        }
        val candidateSongKeys = candidateSongs.mapTo(linkedSetOf()) { song ->
            song.stableKey()
        }
        if (!cancellationRecovery.clearSongCancellationForFreshStart(selection.appContext, candidateSongKeys)) {
            NPLogger.w(
                TAG,
                "批量下载暂缓，旧取消 operation 快照尚未完成: " +
                    "songs=${candidateSongKeys.size}"
            )
            return null
        }
        return AdmittedBatchCandidates(candidateSongs, candidateSongKeys, inFlightOperationSongKeys)
    }

    private suspend fun findBatchStageCandidatesAfterCancellation(
        selection: BatchDownloadStartupSelection,
        preflight: BatchDownloadStartupPreflight,
        candidates: AdmittedBatchCandidates
    ): BatchQueueStageCandidates? {
        val candidateSongs = candidates.songs
        val candidateSongKeys = candidates.songKeys
        // 清除旧停止栅栏可能刚刚释放一个 core operation。初始查询发生在
        // 清除之前，必须再次读取，否则该 operation 不会进入恢复列表，也不会
        // 被新的等待队列接管，最终会在下载管理中留下一个永远不动的任务
        val postClearInFlightOperationsBySongKey =
            DownloadExecutionRoomStore.findReadableOperationsBySongKeys(
                context = selection.appContext,
                songKeys = candidateSongKeys,
                states = IN_FLIGHT_OPERATION_STATES,
                excludeUserStoppedOperations = true,
                excludedOperationIds = candidateSongs
                    .flatMap { song ->
                        downloadCancellation.operationIdsOrEmpty(song.stableKey())
                    }
                    .toSet()
            )
        val postClearInFlightOperationRequests =
            admission.promoteUserInitiatedInFlightRequests(
                context = selection.appContext,
                requests = candidateSongs.mapNotNull { song ->
                    val songKey = song.stableKey()
                    postClearInFlightOperationsBySongKey[songKey]
                        ?.takeIf { request -> request.song.stableKey() == songKey }
                },
                userInitiated = selection.userInitiated,
                requiresWifiNetwork = preflight.requiresWifiNetwork
            )
        DownloadExecutionRoomStore.attachBatchIdentity(
            context = selection.appContext,
            identity = checkNotNull(preflight.durableBatchIdentity),
            requests = postClearInFlightOperationRequests
        )
        val postClearInFlightSongKeys = postClearInFlightOperationRequests
            .mapTo(linkedSetOf()) { request -> request.song.stableKey() }
        preflight.existingRequestsToRecover = (
            preflight.existingRequestsToRecover +
                postClearInFlightOperationRequests.filter { request ->
                    !DownloadExecutionHosts.default.isExecuting(request.operationId)
                }
            ).distinctBy(DownloadExecutionRequest::operationId)
        val stageCandidateSongs = candidateSongs.filterNot { song ->
            song.stableKey() in postClearInFlightSongKeys
        }
        if (stageCandidateSongs.isEmpty()) {
            NPLogger.d(
                TAG,
                "批量下载清除停止栅栏后发现可恢复 operation，跳过重复建队: " +
                    "recovery=${postClearInFlightOperationRequests.size}"
            )
            return null
        }
        return BatchQueueStageCandidates(stageCandidateSongs, postClearInFlightSongKeys)
    }

    private suspend fun settlePreviouslyCompletedBatchSongs(
        selection: BatchDownloadStartupSelection,
        preflight: BatchDownloadStartupPreflight,
        stageCandidateSongs: List<SongItem>
    ): List<SongItem>? {
        // 先用缓存快照做快速对账，不让冷 SAF 全量扫描阻塞首页传输。完整快照由后台对账补齐，未知成员不能被当成已完成
        val existingOperationRequestsBySongKey = DownloadExecutionRoomStore
            .findReadableOperationsBySongKeys(
                context = selection.appContext,
                songKeys = stageCandidateSongs.map(SongItem::stableKey),
                // 等待目录变更的 operation 也必须保留给下面的 staging 路径
                // 复用并提升，不能被预筛提前移出，否则会留下无人接管的等待 operation
                states = HOST_ADMISSION_HANDOFF_STATES +
                    listOf(WAITING_STORAGE_MUTATION_OPERATION_STATE),
                excludeUserStoppedOperations = true
            )
        val existingOperationHeaders = DownloadExecutionRoomStore.readOperationHeaders(
            context = selection.appContext,
            operationIds = existingOperationRequestsBySongKey.values.map(
                DownloadExecutionRequest::operationId
            )
        )
        val existingOperationSongKeys = existingOperationRequestsBySongKey
            .filter { (_, request) ->
                val state = existingOperationHeaders[request.operationId]?.state
                state !in DIRECT_CACHED_COMPLETION_SOURCE_STATES
            }
            .keys
        if (
            preflight.initialDownloadLibrarySnapshot == null ||
            !preflight.initialDownloadLibrarySnapshot.rootEntriesComplete
        ) {
            catalogPublication.scheduleCatalogReconcile(selection.appContext, forceRefresh = true)
            // 不阻塞首个传输；完整快照在后台有界刷新并与 fast index 合并
            scope.launch {
                downloadBatchFinalizationLookup.buildBatchDownloadLibrarySnapshot(selection.appContext)
            }
        }
        val fastCompletedSongKeys = batchPresentation.findFastCompletedBatchSongKeys(
            context = selection.appContext,
            songs = stageCandidateSongs,
            alreadyCompletedSongKeys = preflight.initiallyCompletedSongKeys,
            catalogIndex = preflight.batchCompletionCatalogIndex,
            preflightProbe = preflight.preflightProbe
        )
        preflight.initiallyCompletedSongKeys = preflight.initiallyCompletedSongKeys + fastCompletedSongKeys
        selection.logStartupPhase("preflight_done", preflight.initiallyCompletedSongKeys.size)
        batchPresentation.seedInitialBatchDownloadPresentation(
            context = selection.appContext,
            batchId = selection.batchPresentationId,
            songs = selection.requestedSongs,
            knownCompletedSongKeys = preflight.initiallyCompletedSongKeys
        )
        val preflightCompletedSongKeys = (
            preflight.strictlyCompletedSongKeys.intersect(
                stageCandidateSongs.mapTo(hashSetOf(), SongItem::stableKey)
            ) + fastCompletedSongKeys
            ).filterNot { songKey -> songKey in existingOperationSongKeys }
        if (preflightCompletedSongKeys.isNotEmpty()) {
            DownloadExecutionRoomStore.markInitialBatchMembersCompleted(
                context = selection.appContext,
                identity = checkNotNull(preflight.durableBatchIdentity),
                stableKeys = preflightCompletedSongKeys
            )
            existingOperationRequestsBySongKey
                .filterKeys(preflightCompletedSongKeys::contains)
                .values
                .forEach { request ->
                    val settled = settleAlreadyDownloadedOperation(
                        context = selection.appContext,
                        song = request.song,
                        operationId = request.operationId,
                        expectedAttemptId = request.attemptId,
                        reason = "BATCH_PREFLIGHT_ALREADY_PRESENT"
                    )
                    if (settled) {
                        taskStore.removeDownloadTask(
                            songKey = request.song.stableKey(),
                            expectedAttemptId = request.attemptId
                        )
                        forgetPendingDownloadQueueEntriesForOperation(
                            context = selection.appContext,
                            songKey = request.song.stableKey(),
                            operationId = request.operationId
                        )
                    }
                }
        }
        val songsToStage = stageCandidateSongs.filterNot { song ->
            song.stableKey() in preflightCompletedSongKeys
        }
        if (preflightCompletedSongKeys.isNotEmpty()) {
            NPLogger.d(
                TAG,
                "批量下载启动前快速结算已完成歌曲: " +
                    "completed=${preflightCompletedSongKeys.size}, " +
                    "remaining=${songsToStage.size}, total=${stageCandidateSongs.size}"
            )
        }
        if (songsToStage.isEmpty()) {
            batchPresentation.scheduleCompletedBatchDownloadPresentationRemoval(selection.batchPresentationId)
            return null
        }
        return songsToStage
    }

    private suspend fun stageNewBatchOperations(
        selection: BatchDownloadStartupSelection,
        preflight: BatchDownloadStartupPreflight,
        songsToStage: List<SongItem>
    ): StagedPendingDownloadQueue {
        val canStartFirstDurablePageImmediately = selection.cleanupBeforeStart &&
            !shouldDeferQueuedDownloadStartForNetwork(
                networkType = selection.appContext.currentDownloadNetworkTypeOrNull(),
                mobileDataOverrideAllowed = networkPolicy.mobileDataOverrideAllowed,
                deferForNetworkPolicy = selection.deferForNetworkPolicy
            )
        var firstDurablePagePumpScheduled = false
        val stagedQueue = admission.stageAndPromotePendingDownloadQueue(
            context = selection.appContext,
            songs = songsToStage,
            userInitiated = selection.userInitiated,
            batchIdentity = preflight.durableBatchIdentity,
            requiresWifiNetworkOverride = preflight.requiresWifiNetwork,
            chosenAudioQuality = selection.quality.chosen,
            // 首页 operation 已和持久批次绑定，立即唤醒共享泵
            // 后续页按原队列顺序提升，不再阻塞第一首开始传输
            onPageReady = { _, page ->
                if (
                    !firstDurablePagePumpScheduled &&
                        canStartFirstDurablePageImmediately &&
                        page.operationIds.isNotEmpty()
                ) {
                    firstDurablePagePumpScheduled = scheduling.wakeDownloadExecutionPump(
                        context = selection.appContext,
                        reason = "batch_first_durable_page"
                    )
                    if (firstDurablePagePumpScheduled) {
                        selection.logStartupPhase("first_durable_page_ready", page.operationIds.size)
                    }
                }
            }
        )
        if (stagedQueue.skippedSongKeys.isNotEmpty()) {
            NPLogger.w(
                TAG,
                "批量下载暂未能提升部分持久化意图，保留批次成员等待恢复: " +
                    "skipped=${stagedQueue.skippedSongKeys.size}, " +
                    "requested=${songsToStage.size}"
            )
        }
        return stagedQueue
    }

    private suspend fun scheduleStagedBatchOperations(
        selection: BatchDownloadStartupSelection,
        preflight: BatchDownloadStartupPreflight,
        admissionTicket: Long,
        songsToStage: List<SongItem>,
        inFlightOperationSongKeys: Set<String>,
        postClearInFlightSongKeys: Set<String>,
        stagedQueue: StagedPendingDownloadQueue
    ) {
        val operationIds = stagedQueue.operationIds
        val operationIdsBySongKey = stagedQueue.operationIdsBySongKey
        val batchIdentity = checkNotNull(preflight.durableBatchIdentity)
        var operationHeaders = DownloadExecutionRoomStore.readOperationHeaders(
            context = selection.appContext,
            operationIds = operationIds
        )
        val operationIdsMissingBatchIdentity = operationIds.filter { operationId ->
            val header = operationHeaders[operationId]
            header?.batchId != batchIdentity.batchId ||
                header.batchGeneration != batchIdentity.generation
        }
        if (operationIdsMissingBatchIdentity.isNotEmpty()) {
            val operationRequestsForBinding = resolveOperationRequestsForBatchBinding(
                context = selection.appContext,
                operationIds = operationIdsMissingBatchIdentity,
                knownRequests = stagedQueue.operationRequestsBySongKey.values
            )
            DownloadExecutionRoomStore.attachBatchIdentity(
                context = selection.appContext,
                identity = batchIdentity,
                requests = operationRequestsForBinding
            )
            operationHeaders = DownloadExecutionRoomStore.readOperationHeaders(
                context = selection.appContext,
                operationIds = operationIds
            )
        }
        selection.logStartupPhase("durable_queue_ready", operationIds.size)
        val handedOffSongKeys = operationIdsBySongKey
            .filterValues { operationId ->
                operationHeaders[operationId]?.state in
                    IN_FLIGHT_OPERATION_STATES
            }
            .keys
        if (handedOffSongKeys.isNotEmpty()) {
            batchPresentation.bindBatchDownloadPresentationAttempts(
                batchId = selection.batchPresentationId,
                attemptIdsBySongKey = taskStore.currentTasks()
                    .asSequence()
                    .filter { task -> task.song.stableKey() in handedOffSongKeys }
                    .associate { task -> task.song.stableKey() to task.attemptId },
                operationIdsBySongKey = operationIdsBySongKey
                    .filterKeys(handedOffSongKeys::contains)
            )
        }
        val schedulableSongs = songsToStage.filter { song ->
            val operationId = operationIdsBySongKey[song.stableKey()]
            operationId != null &&
                operationHeaders[operationId]?.state in
                REUSABLE_OPERATION_STATES
        }
        if (schedulableSongs.isEmpty()) {
            NPLogger.d(
                TAG,
                "批量下载 operation 已被其他执行接管: " +
                    "requested=${songsToStage.size}"
            )
            if (
                inFlightOperationSongKeys.isEmpty() &&
                    postClearInFlightSongKeys.isEmpty() &&
                    handedOffSongKeys.isEmpty() &&
                    stagedQueue.skippedSongKeys.isEmpty()
            ) {
                batchPresentations.clearBatchDownloadPresentation(selection.batchPresentationId)
            }
            return
        }
        val requestGeneration = batchRequests.beginDownloadRequestGeneration(schedulableSongs)
        downloadBatchPreparation.startBatchDownloadConfirmed(
            context = selection.appContext,
            songs = schedulableSongs,
            cleanupBeforeStart = selection.cleanupBeforeStart,
            requestGeneration = requestGeneration,
            admissionTicket = admissionTicket,
            deferForNetworkPolicy = selection.deferForNetworkPolicy,
            userInitiated = selection.userInitiated,
            operationIdsBySongKey = operationIdsBySongKey,
            operationRequestsBySongKey = stagedQueue.operationRequestsBySongKey,
            batchPresentationId = selection.batchPresentationId,
            durableBatchIdentity = preflight.durableBatchIdentity,
            initialDownloadLibrarySnapshot = preflight.initialDownloadLibrarySnapshot
        )
    }
}
