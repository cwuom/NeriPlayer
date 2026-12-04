package moe.ouom.neriplayer.core.download.manager.batch.prepare

import moe.ouom.neriplayer.core.download.manager.batch.recovery.DownloadBatchHostScheduling
import moe.ouom.neriplayer.core.download.manager.batch.*
import android.content.Context
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.BatchDownloadSession
import moe.ouom.neriplayer.core.download.BatchOperationScheduleMetadata
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchIdentity
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.HOST_ADMISSION_HANDOFF_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.REUSABLE_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.worker.ForegroundDownloadWorker
import moe.ouom.neriplayer.core.download.generation.DownloadRequestGenerationTracker
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.batch.request.DownloadBatchRequests
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadNetworkPolicyPort
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadRuntime
import moe.ouom.neriplayer.core.download.manager.state.DownloadBatchPresentationRegistry
import moe.ouom.neriplayer.core.download.manager.state.DownloadExecutionState
import moe.ouom.neriplayer.core.download.manager.state.DownloadNetworkPolicyState
import moe.ouom.neriplayer.core.download.policy.shouldDeferQueuedDownloadStartForNetwork
import moe.ouom.neriplayer.core.download.presentation.QueuedDownloadRequest
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.countPendingQueuedDownloads
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.network.currentDownloadParallelism
import moe.ouom.neriplayer.core.player.download.network.resolveDownloadDispatchWindow
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

internal class DownloadBatchPreparation(
    private val admission: DownloadAdmission,
    private val batchPresentation: DownloadBatchPresentation,
    private val batchPresentations: DownloadBatchPresentationRegistry,
    private val batchRequests: DownloadBatchRequests,
    private val catalogPublication: DownloadCatalogPublication,
    private val downloadRuntime: DownloadRuntime,
    private val executionState: DownloadExecutionState,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val networkPolicy: DownloadNetworkPolicyState,
    private val requestGenerationTracker: DownloadRequestGenerationTracker,
    private val taskStore: DownloadTaskStore,
    private val downloadBatchRecovery: DownloadBatchRecovery,
    private val downloadBatchHostScheduling: DownloadBatchHostScheduling,
    private val downloadNetworkPolicyPort: DownloadNetworkPolicyPort,
    private val downloadBatchArtifactPreparation: DownloadBatchArtifactPreparation
) {
    internal suspend fun startBatchDownloadConfirmed(
        context: Context,
        songs: List<SongItem>,
        cleanupBeforeStart: Boolean,
        requestGeneration: Long,
        admissionTicket: Long,
        deferForNetworkPolicy: Boolean,
        operationIdsBySongKey: Map<String, String>,
        operationRequestsBySongKey: Map<String, DownloadExecutionRequest>,
        batchPresentationId: Long,
        durableBatchIdentity: DownloadBatchIdentity? = null,
        initialDownloadLibrarySnapshot: DownloadLibrarySnapshot? = null,
        userInitiated: Boolean = true
    ) {
        if (songs.isEmpty()) return

        runBatchDownloadSession(
            context = context.applicationContext,
            songs = songs,
            cleanupBeforeStart = cleanupBeforeStart,
            requestGeneration = requestGeneration,
            admissionTicket = admissionTicket,
            deferForNetworkPolicy = deferForNetworkPolicy,
            operationIdsBySongKey = operationIdsBySongKey,
            operationRequestsBySongKey = operationRequestsBySongKey,
            batchPresentationId = batchPresentationId,
            durableBatchIdentity = durableBatchIdentity,
            initialDownloadLibrarySnapshot = initialDownloadLibrarySnapshot,
            userInitiated = userInitiated
        )
    }

    internal suspend fun runBatchDownloadSession(
        context: Context,
        songs: List<SongItem>,
        cleanupBeforeStart: Boolean,
        requestGeneration: Long,
        admissionTicket: Long,
        deferForNetworkPolicy: Boolean,
        operationIdsBySongKey: Map<String, String>,
        operationRequestsBySongKey: Map<String, DownloadExecutionRequest>,
        batchPresentationId: Long,
        durableBatchIdentity: DownloadBatchIdentity? = null,
        initialDownloadLibrarySnapshot: DownloadLibrarySnapshot?,
        userInitiated: Boolean
    ) {
        val requestedSongs = songs.distinctBy(SongItem::stableKey)
            .filter { song ->
                requestGenerationTracker.isCurrent(song.stableKey(), requestGeneration)
            }
        if (requestedSongs.isEmpty()) {
            NPLogger.d(TAG, "忽略过期批量下载启动: generation=$requestGeneration")
            batchPresentations.clearBatchDownloadPresentation(batchPresentationId)
            return
        }
        val session = BatchDownloadSession(
            context = context,
            requestedSongs = requestedSongs,
            sourceSongCount = songs.size,
            cleanupBeforeStart = cleanupBeforeStart,
            requestGeneration = requestGeneration,
            admissionTicket = admissionTicket,
            deferForNetworkPolicy = deferForNetworkPolicy,
            userInitiated = userInitiated,
            operationIdsBySongKey = operationIdsBySongKey,
            operationRequestsBySongKey = operationRequestsBySongKey,
            batchPresentationId = batchPresentationId,
            durableBatchIdentity = durableBatchIdentity
                ?: batchPresentations.durableIdentity(batchPresentationId),
            initialDownloadLibrarySnapshot = initialDownloadLibrarySnapshot
        )
        try {
            prepareAndScheduleBatchDownloadSession(session)
        } catch (_: CancellationException) {
            downloadBatchRecovery.cancelPreparedBatchDownloadSession(session)
        } catch (error: Exception) {
            downloadBatchRecovery.failPreparedBatchDownloadSession(session, error)
        }
    }

    internal suspend fun prepareAndScheduleBatchDownloadSession(session: BatchDownloadSession) {
        if (!admission.isDownloadAdmissionTicketCurrentForStableKeys(
                context = session.context,
                admissionTicket = session.admissionTicket,
                stableKeys = session.requestedSongs.map(SongItem::stableKey)
            )
        ) {
            NPLogger.d(
                TAG,
                "清空使批量下载准备过期: ticket=${session.admissionTicket}"
            )
            batchPresentations.clearBatchDownloadPresentation(session.batchPresentationId)
            return
        }
        NPLogger.d(
            TAG,
            "批量下载启动: requested=${session.sourceSongCount}, " +
                "deduped=${session.requestedSongs.size}, " +
                "cleanupBeforeStart=${session.cleanupBeforeStart}, " +
                "persistedQueued=${countPendingQueuedDownloads(session.context)}"
        )
        val claimableSongs = findClaimableBatchDownloadSongs(session)
        if (claimableSongs.isEmpty()) {
            batchPresentations.clearBatchDownloadPresentation(session.batchPresentationId)
            return
        }
        // 全部成员已持久化在 Room，但只有当前调度窗口需要预先创建 task/lease。
        // 否则 606/10000 首任务会在首个网络传输前做同量的 artifact 预处理，
        // 下载数量越多启动越慢；余量由共享泵按页接管
        val claimableWindow = claimableSongs.take(
            resolveDownloadDispatchWindow(currentDownloadParallelism(session.context))
        )
        val hasUnpreparedClaimableSongs = claimableSongs.size > claimableWindow.size
        if (!prepareBatchDownloadTasks(session, claimableWindow)) {
            batchPresentations.clearBatchDownloadPresentation(session.batchPresentationId)
            return
        }
        val deferEarlyHandoffForNetwork = shouldDeferQueuedDownloadStartForNetwork(
            networkType = session.context.currentDownloadNetworkTypeOrNull(),
            mobileDataOverrideAllowed = networkPolicy.mobileDataOverrideAllowed,
            deferForNetworkPolicy = session.deferForNetworkPolicy
        )
        val downloadLibrarySnapshot = session.initialDownloadLibrarySnapshot
            ?: ManagedDownloadStorage.cachedDownloadLibrarySnapshot(
                context = session.context,
                restorePersisted = true
            )
        if (downloadLibrarySnapshot == null || !downloadLibrarySnapshot.rootEntriesComplete) {
            // 冷 SAF 目录快照缺失时保留未知状态，完整扫描只在后台对账，不阻塞首个 operation
            catalogPublication.scheduleCatalogReconcile(session.context, forceRefresh = true)
        }
        batchPresentation.seedInitialBatchDownloadPresentation(
            context = session.context,
            batchId = session.batchPresentationId,
            songs = session.requestedSongs,
            snapshot = downloadLibrarySnapshot
        )
        if (!prepareBatchSessionArtifactClaims(session, claimableWindow)) {
            batchPresentation.clearBatchDownloadPresentationWithoutOutstandingWork(session)
            return
        }
        if (!prepareClaimableBatchWindow(
                session, claimableWindow, downloadLibrarySnapshot, deferEarlyHandoffForNetwork
            )
        ) {
            return
        }
        if (hasUnpreparedClaimableSongs) {
            // 不把万首作业留在内存，首窗完成后让共享水泵继续按 64 条页读取
            session.shouldYieldToSharedPump = true
        }
        val settledAdmitted = if (session.settledSongKeys.isEmpty()) {
            true
        } else {
            admission.admitDownloadMutationForStableKeys(
                context = session.context,
                admissionTicket = session.admissionTicket,
                stableKeys = session.settledSongKeys
            ) { _ ->
                val settledAttemptIds = session.settledAttemptIds.filterKeys { songKey ->
                    songKey in session.settledSongKeys
                }
                taskStore.removeDownloadTasks(settledAttemptIds)
                downloadRuntime.publishOptimisticDownloadedSongs(session.context, session.optimisticDownloadedSongs)
                batchRequests.forgetPendingDownloadQueueEntriesIfCurrent(
                    context = session.context,
                    songKeys = session.settledSongKeys,
                    generation = session.requestGeneration
                )
            }
        }
        if (!settledAdmitted) {
            NPLogger.d(TAG, "清空使批量下载收尾发布过期")
            batchPresentation.clearBatchDownloadPresentationWithoutOutstandingWork(session)
            return
        }
        if (session.pendingSongs.isEmpty()) {
            if (hasUnpreparedClaimableSongs) {
                ForegroundDownloadWorker.schedulePump(session.context)
                return
            }
            batchPresentation.clearBatchDownloadPresentationWithoutOutstandingWork(session)
            NPLogger.d(
                TAG,
                "没有新的批量下载任务: requested=${session.requestedSongs.size}, " +
                    "skippedLocalSongs=${session.skippedLocalSongs}, " +
                    "settledSongKeys=${session.settledSongKeys.size}, " +
                    "persistedQueued=${countPendingQueuedDownloads(session.context)}"
            )
            return
        }
        schedulePreparedBatchSession(session)
    }

    private suspend fun prepareBatchSessionArtifactClaims(
        session: BatchDownloadSession,
        claimableWindow: List<SongItem>
    ): Boolean {
        val songsToPrepare = claimableWindow.filter { song ->
            session.operationStatesBySongKey[song.stableKey()] in
                REUSABLE_OPERATION_STATES
        }
        if (songsToPrepare.isEmpty()) return true
        return admission.admitDownloadMutationForStableKeys(
            context = session.context,
            admissionTicket = session.admissionTicket,
            stableKeys = songsToPrepare.map(SongItem::stableKey)
        ) {
            val claims = managedDownloadArtifactCoordinator.prepareMissingArtifacts(
                context = session.context,
                songs = songsToPrepare,
                leaseOwnerIds = songsToPrepare.associate { song ->
                    song.stableKey() to checkNotNull(
                        session.artifactLeaseIdsBySongKey[song.stableKey()]
                    )
                }
            )
            claims.forEach { (songKey, claim) ->
                session.artifactClaims[songKey] = claim
                claim.artifact.leaseId?.let { leaseId ->
                    executionState.bindArtifactLease(songKey, leaseId)
                }
            }
        }
    }

    private suspend fun prepareClaimableBatchWindow(
        session: BatchDownloadSession,
        claimableWindow: List<SongItem>,
        downloadLibrarySnapshot: DownloadLibrarySnapshot?,
        deferEarlyHandoffForNetwork: Boolean
    ): Boolean {
        for (song in claimableWindow) {
            if (!admission.isDownloadAdmissionTicketCurrent(
                    context = session.context,
                    admissionTicket = session.admissionTicket,
                    stableKey = song.stableKey(),
                    operationId = session.operationIdsBySongKey[song.stableKey()]
                )
            ) {
                NPLogger.d(
                    TAG,
                    "清空使批量下载准备提前结束: ticket=${session.admissionTicket}"
                )
                batchPresentation.clearBatchDownloadPresentationWithoutOutstandingWork(session)
                return false
            }
            if (!prepareBatchDownloadSong(session, song, downloadLibrarySnapshot)) {
                batchPresentation.clearBatchDownloadPresentationWithoutOutstandingWork(session)
                return false
            }
            if (!deferEarlyHandoffForNetwork && !session.shouldYieldToSharedPump) {
                // 每首准备完成即交给 dispatch window，不能反复扫描整个 pending 列表
                // 否则 847 首会退化成 O(n2)，越到队尾越慢
                val request = session.pendingSongs.lastOrNull { candidate ->
                    candidate.song.stableKey() == song.stableKey() &&
                        candidate.song.stableKey() !in session.scheduledSongKeys
                }
                if (request != null) {
                    val admitted = downloadBatchHostScheduling.schedulePendingBatchDownload(
                        session = session,
                        request = request,
                        pendingAttemptIds = mapOf(request.song.stableKey() to request.attemptId)
                    )
                    if (!admitted) {
                        batchPresentation.clearBatchDownloadPresentationWithoutOutstandingWork(session)
                        return false
                    }
                }
                if (session.shouldYieldToSharedPump) {
                    // 宿主窗口已满时，剩余 operation 已经持久化在 Room，
                    // 不必继续逐首 claim 才能让共享泵开始工作
                    NPLogger.d(
                        TAG,
                        "批量准备达到共享泵背压窗口，提前交接剩余任务: " +
                            "prepared=${session.pendingSongs.size}, " +
                            "remaining=${claimableWindow.size - session.pendingSongs.size}"
                    )
                    break
                }
            }
        }
        return true
    }

    private suspend fun schedulePreparedBatchSession(session: BatchDownloadSession) {
        val pendingAttemptIds = session.pendingSongs.associate { request ->
            request.song.stableKey() to request.attemptId
        }
        var deferredSongKeys = emptySet<String>()
        val deferredAdmitted = admission.admitDownloadMutationForStableKeys(
            context = session.context,
            admissionTicket = session.admissionTicket,
            stableKeys = session.pendingSongs.map { request -> request.song.stableKey() }
        ) { _ ->
            deferredSongKeys = downloadNetworkPolicyPort.deferQueuedDownloadStartForNetworkPolicyIfNeeded(
                context = session.context,
                songs = session.pendingSongs.map(QueuedDownloadRequest::song),
                attemptIdsBySongKey = pendingAttemptIds,
                requestGeneration = session.requestGeneration,
                reason = "batch_start",
                deferForNetworkPolicy = session.deferForNetworkPolicy
            )
        }
        if (!deferredAdmitted) {
            NPLogger.d(TAG, "清空使批量下载网络策略收尾过期")
            batchPresentation.clearBatchDownloadPresentationWithoutOutstandingWork(session)
            return
        }
        val schedulableRequests = session.pendingSongs.filterNot { request ->
            request.song.stableKey() in deferredSongKeys
        }
        if (schedulableRequests.isEmpty()) {
            return
        }
        if (session.shouldYieldToSharedPump) {
            val pumpScheduled = ForegroundDownloadWorker.schedulePump(session.context)
            if (!pumpScheduled) {
                NPLogger.w(
                    TAG,
                    "批量下载共享泵调度失败，保留 Room 队列等待恢复: " +
                        "pendingSongs=${schedulableRequests.size}"
                )
            }
            NPLogger.d(
                TAG,
                "批量下载已切换共享泵接管: " +
                    "pendingSongs=${schedulableRequests.size}, " +
                    "preparedQueuedSongs=${session.preparedQueuedSongs}"
            )
            return
        }
        NPLogger.d(
            TAG,
            "批量下载正式开始: pendingSongs=${schedulableRequests.size}, " +
                "waitingForWifi=${deferredSongKeys.size}, " +
                "preparedQueuedSongs=${session.preparedQueuedSongs}, " +
                "settledSongKeys=${session.settledSongKeys.size}"
        )
        downloadBatchHostScheduling.schedulePendingBatchDownloads(
            session = session,
            pendingAttemptIds = pendingAttemptIds,
            requests = schedulableRequests
        )
    }

    internal suspend fun prepareBatchDownloadTasks(
        session: BatchDownloadSession,
        songs: List<SongItem>
    ): Boolean {
        var preparedAttemptIds = emptyMap<String, Long>()
        val admitted = admission.admitDownloadMutationForStableKeys(
            context = session.context,
            admissionTicket = session.admissionTicket,
            stableKeys = songs.map(SongItem::stableKey)
        ) batchTaskAdmission@{ _ ->
            val operationIds = songs.mapNotNull { song ->
                session.operationIdsBySongKey[song.stableKey()]
            }
            val operationHeaders = DownloadExecutionRoomStore.readOperationHeaders(
                context = session.context,
                operationIds = operationIds
            )
            val directRequestsByOperationId = session.operationRequestsBySongKey.values
                .associateBy(DownloadExecutionRequest::operationId)
            val fallbackMetadata = DownloadExecutionRoomStore.readOperationRequestMetadata(
                context = session.context,
                operationIds = operationIds.filterNot { operationId ->
                    operationId in directRequestsByOperationId
                }
            )
            val durableAttemptIds = linkedMapOf<String, Long>()
            val taskSongs = songs.filter songFilter@{ song ->
                val songKey = song.stableKey()
                val operationId = session.operationIdsBySongKey[songKey]
                    ?: return@songFilter false
                if (
                    !requestGenerationTracker.isCurrent(songKey, session.requestGeneration)
                ) {
                    return@songFilter false
                }
                val header = operationHeaders[operationId]
                    ?.takeIf { item ->
                        item.stableKey == songKey &&
                            item.state in HOST_ADMISSION_HANDOFF_STATES
                    }
                    ?: return@songFilter false
                session.operationStatesBySongKey[songKey] = header.state
                val directRequest = directRequestsByOperationId[operationId]
                    ?.takeIf { request -> request.song.stableKey() == songKey }
                val snapshot = fallbackMetadata[operationId]
                if (directRequest == null && snapshot == null) {
                    return@songFilter false
                }
                val scheduleMetadata = directRequest?.let { request ->
                    BatchOperationScheduleMetadata(
                        operationId = operationId,
                        preserveStaging = request.preserveStaging,
                        requiresWifiNetwork = request.requiresWifiNetwork,
                        attemptId = request.attemptId,
                        artifactLeaseId = request.artifactLeaseId,
                        userInitiated = request.userInitiated,
                        downloadAudioQuality = request.downloadAudioQuality
                    )
                } ?: snapshot?.let { metadata ->
                    BatchOperationScheduleMetadata(
                        operationId = operationId,
                        preserveStaging = metadata.preserveStaging,
                        requiresWifiNetwork = metadata.requiresWifiNetwork,
                        attemptId = metadata.attemptId,
                        artifactLeaseId = metadata.artifactLeaseId,
                        userInitiated = metadata.userInitiated,
                        downloadAudioQuality = metadata.downloadAudioQuality
                    )
                } ?: return@songFilter false
                session.scheduleMetadataBySongKey[songKey] = scheduleMetadata
                session.artifactLeaseIdsBySongKey[songKey] = scheduleMetadata.artifactLeaseId
                scheduleMetadata.attemptId?.takeIf { attemptId -> attemptId > 0L }
                    ?.let { attemptId -> durableAttemptIds[songKey] = attemptId }
                true
            }
            preparedAttemptIds = taskStore.ensureDownloadTasks(
                songs = taskSongs,
                status = DownloadStatus.QUEUED,
                durableAttemptIds = durableAttemptIds
            )
            session.preparedAttemptIds.putAll(preparedAttemptIds)
            batchPresentation.bindBatchDownloadPresentationAttempts(
                batchId = session.batchPresentationId,
                attemptIdsBySongKey = preparedAttemptIds,
                operationIdsBySongKey = session.operationIdsBySongKey
                    .filterKeys(preparedAttemptIds::containsKey)
            )
        }
        if (!admitted) {
            NPLogger.d(
                TAG,
                "清空任务已使批量任务预创建过期: requested=${songs.size}"
            )
            return false
        }
        return preparedAttemptIds.isNotEmpty()
    }

    internal suspend fun findClaimableBatchDownloadSongs(
        session: BatchDownloadSession
    ): List<SongItem> {
        val currentRequestedSongs = session.requestedSongs.filter { song ->
            requestGenerationTracker.isCurrent(song.stableKey(), session.requestGeneration)
        }
        if (currentRequestedSongs.isEmpty()) {
            NPLogger.d(
                TAG,
                "批量下载准备前请求已过期: generation=${session.requestGeneration}"
            )
            return emptyList()
        }
        val operationHeaders = DownloadExecutionRoomStore.readOperationHeaders(
            context = session.context,
            operationIds = currentRequestedSongs.mapNotNull { song ->
                session.operationIdsBySongKey[song.stableKey()]
            }
        )
        val claimableSongs = currentRequestedSongs.filter { song ->
            val songKey = song.stableKey()
            val operationId = session.operationIdsBySongKey[songKey]
            val header = operationId?.let(operationHeaders::get)
            header?.stableKey == songKey &&
                header.state in HOST_ADMISSION_HANDOFF_STATES
        }
        if (claimableSongs.isEmpty()) {
            NPLogger.d(TAG, "批量下载 operation 已在 claim 前被其他执行接管")
        }
        return claimableSongs
    }

    internal suspend fun prepareBatchDownloadSong(
        session: BatchDownloadSession,
        song: SongItem,
        downloadLibrarySnapshot: DownloadLibrarySnapshot?
    ): Boolean {
        val admitted = admission.admitDownloadMutation(
            context = session.context,
            admissionTicket = session.admissionTicket,
            stableKey = song.stableKey(),
            operationId = session.operationIdsBySongKey[song.stableKey()]
        ) {
            downloadBatchArtifactPreparation.prepareBatchDownloadSongAdmitted(
                session = session,
                song = song,
                downloadLibrarySnapshot = downloadLibrarySnapshot
            )
        }
        if (!admitted) {
            NPLogger.d(
                TAG,
                "清空使批量单项准备过期: song=${song.name}, " +
                    "operationId=${session.operationIdsBySongKey[song.stableKey()]}"
            )
        }
        return admitted
    }
}
