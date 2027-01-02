package moe.ouom.neriplayer.core.download.manager.admission

import moe.ouom.neriplayer.core.download.manager.facade.isBatchWaitingOperationReadableImpl
import moe.ouom.neriplayer.core.download.manager.facade.resolveBatchWaitingOperationStableKeyImpl
import android.content.Context
import androidx.room.withTransaction
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StagedPendingDownloadQueue
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.catalog.PersistentDownloadedSongDeleteIntentStore
import moe.ouom.neriplayer.core.download.execution.clear.DIRECTORY_CHANGE_DOWNLOAD_DEFERRED_ERROR
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.CancellationBoundary
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchIdentity
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.IN_FLIGHT_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.OperationIdentity
import moe.ouom.neriplayer.core.download.execution.persistence.OperationRequestMetadata
import moe.ouom.neriplayer.core.download.execution.persistence.REUSABLE_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.manager.state.DownloadNetworkPolicyState
import moe.ouom.neriplayer.core.download.manager.state.DownloadStartupRecoveryState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongDeleteState
import moe.ouom.neriplayer.core.download.manager.state.PostponedArtifactRecovery
import moe.ouom.neriplayer.core.download.policy.isWifiBoundNetworkPolicyObservationCurrent
import moe.ouom.neriplayer.core.download.policy.nextDownloadOperationCreatedAtMs
import moe.ouom.neriplayer.core.download.quality.changeReusedDownloadQuality
import moe.ouom.neriplayer.core.download.storage.migration.ManagedDownloadMigrationWorker
import moe.ouom.neriplayer.core.download.storage.queue.DownloadRecoveryRoomStore
import moe.ouom.neriplayer.core.player.download.network.currentDownloadParallelism
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.settings.download.resolveDownloadAudioQualitySelection
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

internal const val DOWNLOADED_SONG_DELETE_BARRIER_POLL_MS = 25L
internal const val STARTUP_ARTIFACT_RECOVERY_HANDOFF_DELAY_MS = 250L
/** 批量 operation 持久化使用有界页，避免单个 Room 事务占满大批选择 */
internal const val BATCH_OPERATION_STAGE_PAGE_SIZE = 64

internal fun isDownloadClearFenceActive(
    context: Context,
    stableKey: String? = null,
    operationId: String? = null
): Boolean {
    val appContext = context.applicationContext
    return if (stableKey == null && operationId == null) {
        PersistentDownloadClearFenceStore.isActive(appContext)
    } else {
        PersistentDownloadClearFenceStore.isBlocked(
            context = appContext,
            stableKey = stableKey,
            operationId = operationId
        )
    }
}

internal suspend fun resolveOperationRequestsForBatchBinding(
    context: Context,
    operationIds: Collection<String>,
    knownRequests: Collection<DownloadExecutionRequest>
): List<DownloadExecutionRequest> {
    val normalizedOperationIds = operationIds
        .asSequence()
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinct()
        .toList()
    val requestedOperationIds = normalizedOperationIds.toHashSet()
    val knownRequestsByOperationId = knownRequests
        .asSequence()
        .filter { request -> request.operationId in requestedOperationIds }
        .distinctBy(DownloadExecutionRequest::operationId)
        .associateBy(DownloadExecutionRequest::operationId)
    val missingOperationIds = normalizedOperationIds
        .filterNot(knownRequestsByOperationId::containsKey)
    if (missingOperationIds.isEmpty()) {
        return normalizedOperationIds.mapNotNull(knownRequestsByOperationId::get)
    }
    val restoredRequests = DownloadExecutionRoomStore.readOperationSnapshots(
        context = context.applicationContext,
        operationIds = missingOperationIds
    ).mapValues { (_, snapshot) -> snapshot.request }
    return normalizedOperationIds.mapNotNull { operationId ->
        knownRequestsByOperationId[operationId] ?: restoredRequests[operationId]
    }
}

internal class DownloadAdmission(
    private val scope: CoroutineScope,
    private val downloadAdmissionGate: DownloadAdmissionGate,
    private val startupRecoveryState: DownloadStartupRecoveryState,
    private val networkPolicy: DownloadNetworkPolicyState,
    private val downloadCancellation: DownloadCancellationState,
    private val downloadedSongDeletes: DownloadedSongDeleteState,
    private val port: DownloadAdmissionPort
) {
    fun openDownloadAdmissionTicketOrNull(
        context: Context,
        stableKey: String? = null,
        operationId: String? = null
    ): Long? {
        val appContext = context.applicationContext
        if (isDownloadClearFenceActive(appContext, stableKey, operationId)) {
            return null
        }
        val ticket = downloadAdmissionGate.openTicketOrNull() ?: return null
        return ticket.takeIf {
            !isDownloadClearFenceActive(appContext, stableKey, operationId) &&
                downloadAdmissionGate.openTicketOrNull() == it
        }
    }

    fun isDownloadAdmissionTicketCurrent(
        context: Context,
        admissionTicket: Long,
        stableKey: String? = null,
        operationId: String? = null
    ): Boolean {
        return !isDownloadClearFenceActive(context, stableKey, operationId) &&
            downloadAdmissionGate.openTicketOrNull() == admissionTicket
    }

    fun openDownloadAdmissionTicketForStableKeysOrNull(
        context: Context,
        stableKeys: Collection<String>
    ): Long? {
        val keys = stableKeys.map(String::trim).filter(String::isNotBlank).distinct()
        if (keys.isEmpty()) return null
        val ticket = downloadAdmissionGate.openTicketOrNull() ?: return null
        return ticket.takeIf { candidate ->
            downloadAdmissionGate.openTicketOrNull() == candidate && !isAnyKeyFenced(context, keys)
        }
    }

    fun isDownloadAdmissionTicketCurrentForStableKeys(
        context: Context,
        admissionTicket: Long,
        stableKeys: Collection<String>
    ): Boolean {
        val keys = stableKeys.map(String::trim).filter(String::isNotBlank).distinct()
        return keys.isNotEmpty() &&
            downloadAdmissionGate.openTicketOrNull() == admissionTicket && !isAnyKeyFenced(context, keys)
    }

    /** 没有清空在进行时查一次就够，不必为整批歌曲各读一遍文件状态 */
    private fun isAnyKeyFenced(context: Context, keys: Collection<String>): Boolean =
        isDownloadClearFenceActive(context) && keys.any { key -> isDownloadClearFenceActive(context, stableKey = key) }

    /** 拿到 [admissionTicket] 以后，用户取消过全部下载 */
    fun downloadsCancelledSince(admissionTicket: Long): Boolean = downloadAdmissionGate.ticket() != admissionTicket

    suspend fun awaitDownloadAdmissionTicketForStableKeys(
        context: Context,
        stableKeys: Collection<String>
    ): Long {
        val keys = stableKeys.map(String::trim).filter(String::isNotBlank).distinct()
        require(keys.isNotEmpty()) { "stableKeys must not be empty" }
        while (true) {
            val openTicket = downloadAdmissionGate.openTicketOrNull()
            if (openTicket != null && !isAnyKeyFenced(context, keys)) {
                return openTicket
            }
            if (openTicket == null) {
                downloadAdmissionGate.awaitOpen()
            } else {
                delay(DOWNLOADED_SONG_DELETE_BARRIER_POLL_MS.milliseconds)
            }
        }
    }

    suspend fun admitDownloadMutationForStableKeys(
        context: Context,
        admissionTicket: Long,
        stableKeys: Collection<String>,
        block: suspend (Set<String>) -> Unit
    ): Boolean {
        val normalizedKeys = stableKeys
            .map(String::trim)
            .filter(String::isNotBlank)
            .toSet()
        if (normalizedKeys.isEmpty()) return false
        var ranBlock = false
        val admitted = downloadAdmissionGate.admit(admissionTicket) {
            if (isAnyKeyFenced(context, normalizedKeys)) {
                return@admit
            }
            ranBlock = true
            block(normalizedKeys)
        }
        return admitted && ranBlock
    }

    /** 启动时没等到的目录扫描终于发布，补上当时欠的收尾；期间换过目录或清空过下载就作废 */
    fun schedulePostponedArtifactRecovery(context: Context, publishedRootKey: String?) {
        val postponed = startupRecoveryState.postponedArtifactRecovery.current() ?: return
        if (postponed.rootKey != publishedRootKey ||
            !isDownloadAdmissionTicketCurrent(context, postponed.admissionTicket)
        ) {
            NPLogger.d(TAG, "启动扫描期间换过目录或清空过下载，不再补做 artifact 收尾")
            startupRecoveryState.postponedArtifactRecovery.close()
            return
        }
        NPLogger.i(TAG, "启动目录扫描已在后台发布，补做 artifact 收尾")
        scheduleStartupArtifactRecovery(context, postponed)
    }

    fun scheduleStartupArtifactRecovery(context: Context, postponed: PostponedArtifactRecovery? = null) {
        val appContext = context.applicationContext
        if (!startupRecoveryState.startupArtifactRecovery.tryBegin()) {
            NPLogger.d(TAG, "跳过重复的启动 artifact 收尾调度")
            return
        }
        scope.launch {
            try {
                delay(STARTUP_ARTIFACT_RECOVERY_HANDOFF_DELAY_MS.milliseconds)
                startupRecoveryState.startupRecoveryMutex.withLock {
                    val admissionTicket = postponed?.admissionTicket ?: downloadAdmissionGate.openTicketOrNull()
                    if (
                        admissionTicket == null ||
                            isDownloadClearFenceActive(appContext) ||
                            !isDownloadAdmissionTicketCurrent(appContext, admissionTicket)
                    ) {
                        NPLogger.d(TAG, "下载清空栅栏仍生效，保留启动 artifact 收尾凭据")
                    } else {
                        val directoryMutationLease =
                            ManagedDownloadDirectoryMutationFence.acquireRecoveryLeaseOrNull(
                                appContext
                            )
                        if (directoryMutationLease == null) {
                            NPLogger.d(
                                TAG,
                                "目录迁移占用恢复入口，保留启动 artifact 收尾凭据"
                            )
                        } else {
                            try {
                                if (
                                    !isDownloadAdmissionTicketCurrent(
                                        appContext,
                                        admissionTicket
                                    ) || !claimPostponedRecovery(appContext, postponed)
                                ) {
                                    NPLogger.d(
                                        TAG,
                                        "启动恢复取租约后发现下载已清空、目录已更换或已经补做过，保留 artifact 凭据"
                                    )
                                } else {
                                    port.recoverPendingAudioWritesFromRoot(
                                        context = appContext,
                                        admissionTicket = admissionTicket
                                    )
                                    yield()
                                    if (isPostponedRootCurrent(appContext, postponed)) {
                                        port.recoverUnfinalizedPublishedAudioFromRoot(
                                            context = appContext,
                                            admissionTicket = admissionTicket
                                        )
                                    }
                                }
                            } finally {
                                directoryMutationLease.close()
                            }
                        }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                NPLogger.w(
                    TAG,
                    "启动 artifact 收尾失败，保留持久凭据等待后续重试: ${error.message}",
                    error
                )
            } finally {
                startupRecoveryState.startupArtifactRecovery.finish()
            }
        }
    }

    private suspend fun claimPostponedRecovery(context: Context, postponed: PostponedArtifactRecovery?): Boolean =
        postponed == null || isPostponedRootCurrent(context, postponed) &&
            startupRecoveryState.postponedArtifactRecovery.claim(postponed)

    private suspend fun isPostponedRootCurrent(context: Context, postponed: PostponedArtifactRecovery?): Boolean =
        postponed == null || postponed.rootKey == ManagedDownloadStorage.currentSnapshotRootKey(context)

    fun isWifiBoundNetworkPolicyStillRequired(
        context: Context,
        snapshotEpoch: Long
    ): Boolean {
        return !isDownloadClearFenceActive(context) &&
            isWifiBoundNetworkPolicyObservationCurrent(
                snapshotEpoch = snapshotEpoch,
                currentEpoch = networkPolicy.wifiBoundPolicyEpoch(),
                currentNetworkType = context.applicationContext.currentDownloadNetworkTypeOrNull()
            )
    }

    inline fun mutateWifiBoundNetworkPolicyIfStillRequired(
        context: Context,
        snapshotEpoch: Long,
        mutation: () -> Unit
    ): Boolean {
        return synchronized(networkPolicy.wifiBoundPolicyMutationLock) {
            if (!isWifiBoundNetworkPolicyStillRequired(context, snapshotEpoch)) {
                false
            } else {
                mutation()
                true
            }
        }
    }

    fun recoverWifiBoundDownloadsIfNetworkPolicyExpired(
        context: Context,
        snapshotEpoch: Long,
        reason: String
    ) {
        if (
            !isWifiBoundNetworkPolicyStillRequired(context, snapshotEpoch) &&
                context.applicationContext.currentDownloadNetworkTypeOrNull() == TrafficNetworkType.WIFI
        ) {
            port.recoverPendingDownloadsForNetworkRestored(context, reason)
        }
    }

    suspend fun awaitDownloadAdmissionTicket(
        context: Context,
        stableKey: String? = null,
        operationId: String? = null
    ): Long {
        val appContext = context.applicationContext
        while (true) {
            val openTicket = downloadAdmissionGate.openTicketOrNull()
            if (
                openTicket != null &&
                    !isDownloadClearFenceActive(appContext, stableKey, operationId)
            ) {
                return openTicket
            }
            if (openTicket == null) {
                downloadAdmissionGate.awaitOpen()
            } else {
                delay(DOWNLOADED_SONG_DELETE_BARRIER_POLL_MS.milliseconds)
            }
        }
    }

    suspend fun admitDownloadMutation(
        context: Context,
        admissionTicket: Long,
        stableKey: String? = null,
        operationId: String? = null,
        block: suspend () -> Unit
    ): Boolean {
        val appContext = context.applicationContext
        if (
            isDownloadClearFenceActive(appContext, stableKey, operationId) ||
                downloadAdmissionGate.openTicketOrNull() != admissionTicket
        ) {
            return false
        }
        var ranBlock = false
        val admitted = downloadAdmissionGate.admit(admissionTicket) admission@{
            if (isDownloadClearFenceActive(appContext, stableKey, operationId)) {
                return@admission
            }
            ranBlock = true
            block()
        }
        return admitted && ranBlock
    }

    suspend fun admitArtifactRecoveryMutation(
        context: Context,
        admissionTicket: Long?,
        block: suspend () -> Unit
    ): Boolean {
        if (admissionTicket == null) {
            NPLogger.d(TAG, "无下载准入票据，跳过 artifact 恢复 mutation")
            return false
        }
        return admitDownloadMutation(
            context = context,
            admissionTicket = admissionTicket,
            block = block
        )
    }

    suspend fun stageAndPromotePendingDownloadQueue(
        context: Context,
        songs: List<SongItem>,
        userInitiated: Boolean,
        batchIdentity: DownloadBatchIdentity? = null,
        requiresWifiNetworkOverride: Boolean? = null,
        chosenAudioQuality: DownloadAudioQualitySelection? = null,
        onPageReady: suspend (pageIndex: Int, page: StagedPendingDownloadQueue) -> Unit =
            { _, _ -> }
    ): StagedPendingDownloadQueue {
        val distinctSongs = songs.distinctBy(SongItem::stableKey)
        if (distinctSongs.isEmpty()) {
            return StagedPendingDownloadQueue(
                operationIds = emptyList(),
                skippedSongKeys = emptySet()
            )
        }
        val operationCreatedAtMs = nextDownloadOperationCreatedAtMs(
            requestedAtMs = System.currentTimeMillis(),
            cancellationCutoffs = distinctSongs.mapNotNull { song ->
                downloadCancellation.snapshotCutoff(song.stableKey())
            }
        )
        val appContext = context.applicationContext
        val database = NeriUserDataDatabase.getInstance(appContext)
        val excludedOperationIds = distinctSongs
            .flatMap { song -> downloadCancellation.operationIdsOrEmpty(song.stableKey()) }
            .toSet()
        val forceNewOperationForStableKeys = distinctSongs
            .map(SongItem::stableKey)
            .filter(downloadCancellation::requiresForceNew)
            .toSet()
        val currentNetworkType = appContext.currentDownloadNetworkTypeOrNull()
        val requiresWifiNetwork = requiresWifiNetworkOverride ?: (
            !userInitiated || currentNetworkType == null || currentNetworkType == TrafficNetworkType.WIFI
            )
        val downloadAudioQuality = chosenAudioQuality ?: resolveDownloadAudioQualitySelection(appContext)
        val waitingBatch = stageBatchWaitingRequests(
            appContext,
            database,
            distinctSongs,
            batchIdentity,
            operationCreatedAtMs,
            userInitiated,
            requiresWifiNetwork,
            downloadAudioQuality,
            chosenAudioQuality,
            excludedOperationIds,
            forceNewOperationForStableKeys
        )
        val waitingRequestsBySongKey = waitingBatch.requestsByOperationId.values
            .associateBy { it.song.stableKey() }
        // 已落库的替代任务不再需要强制新建，尾部准备中断后也应复用这一代
        forceNewOperationForStableKeys
            .filter(waitingRequestsBySongKey::containsKey)
            .forEach(downloadCancellation::clearForceNew)
        val operationIds = linkedSetOf<String>()
        val skippedSongKeys = linkedSetOf<String>()
        val operationIdsBySongKey = linkedMapOf<String, String>()
        val operationRequestsBySongKey = linkedMapOf<String, DownloadExecutionRequest>()
        val firstPageSize = currentDownloadParallelism(context)
            .coerceIn(1, BATCH_OPERATION_STAGE_PAGE_SIZE)
        // 先提升当前传输窗口，后续保持较大事务页以减少写入开销
        val pages = sequence {
            yield(distinctSongs.take(firstPageSize))
            yieldAll(distinctSongs.asSequence().drop(firstPageSize).chunked(BATCH_OPERATION_STAGE_PAGE_SIZE))
        }
        pages.forEachIndexed { pageIndex, page ->
            val pageRequests = page.mapNotNull { waitingRequestsBySongKey[it.stableKey()] }
            val stagedPage = stageAndPromotePendingDownloadQueuePage(
                context = context,
                songs = page,
                userInitiated = userInitiated,
                waitingBatch = DownloadRecoveryRoomStore.WaitingStorageMutationBatchResult(
                    operationIds = pageRequests.map(DownloadExecutionRequest::operationId),
                    requestsByOperationId = pageRequests.associateBy(DownloadExecutionRequest::operationId)
                ),
                requiresWifiNetwork = requiresWifiNetwork
            )
            if (batchIdentity != null && stagedPage.operationIds.isNotEmpty()) {
                val bindingRequests = resolveOperationRequestsForBatchBinding(
                    context = context.applicationContext,
                    operationIds = stagedPage.operationIds,
                    knownRequests = stagedPage.operationRequestsBySongKey.values
                )
                DownloadExecutionRoomStore.attachBatchIdentity(
                    context = context.applicationContext,
                    identity = batchIdentity,
                    requests = bindingRequests
                )
            }
            onPageReady(pageIndex, stagedPage)
            operationIds += stagedPage.operationIds
            skippedSongKeys += stagedPage.skippedSongKeys
            stagedPage.operationIdsBySongKey.forEach { (songKey, operationId) ->
                operationIdsBySongKey.putIfAbsent(songKey, operationId)
            }
            stagedPage.operationRequestsBySongKey.forEach { (songKey, request) ->
                operationRequestsBySongKey.putIfAbsent(songKey, request)
            }
        }
        return StagedPendingDownloadQueue(
            operationIds = operationIds.toList(),
            skippedSongKeys = skippedSongKeys,
            operationIdsBySongKey = operationIdsBySongKey,
            operationRequestsBySongKey = operationRequestsBySongKey
        )
    }

    private suspend fun stageBatchWaitingRequests(
        appContext: Context,
        database: NeriUserDataDatabase,
        distinctSongs: List<SongItem>,
        batchIdentity: DownloadBatchIdentity?,
        operationCreatedAtMs: Long,
        userInitiated: Boolean,
        requiresWifiNetwork: Boolean,
        downloadAudioQuality: DownloadAudioQualitySelection,
        chosenAudioQuality: DownloadAudioQualitySelection?,
        excludedOperationIds: Set<String>,
        forceNewOperationForStableKeys: Set<String>
    ): DownloadRecoveryRoomStore.WaitingStorageMutationBatchResult {
        // 首批交接前保存整批载荷，进程退出后尾部歌曲仍可沿原恢复入口继续
        return database.withTransaction {
            if (batchIdentity != null) {
                DownloadExecutionRoomStore.prepareBatchMembersForTransfer(
                    context = appContext,
                    identity = batchIdentity,
                    stableKeys = distinctSongs.map(SongItem::stableKey),
                    database = database
                )
            }
            if (chosenAudioQuality != null) {
                changeReusedDownloadQuality(
                    appContext, database, distinctSongs.map(SongItem::stableKey) - forceNewOperationForStableKeys,
                    chosenAudioQuality, excludedOperationIds
                )
            }
            val waiting = DownloadRecoveryRoomStore(appContext, database)
                .upsertWaitingStorageMutationWithRequests(
                    songs = distinctSongs,
                    nowMs = operationCreatedAtMs,
                    userInitiated = userInitiated,
                    requiresWifiNetwork = requiresWifiNetwork,
                    downloadAudioQuality = downloadAudioQuality,
                    excludedOperationIds = excludedOperationIds,
                    forceNewOperationForStableKeys = forceNewOperationForStableKeys,
                    batchIdentity = batchIdentity
                )
            if (batchIdentity != null) {
                val waitingKeys = waiting.requestsByOperationId.values
                    .mapTo(hashSetOf()) { it.song.stableKey() }
                val reusedRequests = DownloadExecutionRoomStore.findReadableOperationsBySongKeys(
                    context = appContext,
                    songKeys = distinctSongs.map(SongItem::stableKey).filterNot(waitingKeys::contains),
                    states = REUSABLE_OPERATION_STATES +
                        IN_FLIGHT_OPERATION_STATES,
                    excludeUserStoppedOperations = true,
                    excludedOperationIds = excludedOperationIds,
                    database = database
                ).values.map { request ->
                    if (userInitiated && !request.userInitiated) {
                        DownloadExecutionRoomStore.promoteUserInitiatedOperation(
                            context = appContext,
                            operationId = request.operationId,
                            stableKey = request.song.stableKey(),
                            database = database,
                            requiresWifiNetwork = requiresWifiNetwork
                        ) ?: request
                    } else {
                        request
                    }
                }
                DownloadExecutionRoomStore.attachBatchIdentity(
                    context = appContext,
                    identity = batchIdentity,
                    requests = waiting.requestsByOperationId.values.filter { request ->
                        request.batchId != batchIdentity.batchId ||
                            request.batchGeneration != batchIdentity.generation
                    } + reusedRequests,
                    database = database
                )
            }
            waiting
        }
    }

    suspend fun stageAndPromotePendingDownloadQueuePage(
        context: Context,
        songs: List<SongItem>,
        userInitiated: Boolean,
        waitingBatch: DownloadRecoveryRoomStore.WaitingStorageMutationBatchResult,
        requiresWifiNetwork: Boolean
    ): StagedPendingDownloadQueue {
        val distinctSongs = songs.distinctBy(SongItem::stableKey)
        if (distinctSongs.isEmpty()) {
            return StagedPendingDownloadQueue(
                operationIds = emptyList(),
                skippedSongKeys = emptySet()
            )
        }
        // 取消后的旧 operation 仍可能短暂处于 RUNNING 或 CANCEL_REQUESTED。
        // 它们必须留给取消收敛，新的用户意图要分配全新的 operation 身份
        val excludedOperationIds = distinctSongs
            .flatMap { song -> downloadCancellation.operationIdsOrEmpty(song.stableKey()) }
            .toSet()
        val recoveryStore = DownloadRecoveryRoomStore(context.applicationContext)
        val effectiveExistingReusableOperationsBySongKey = findReusablePageOperations(
            context, distinctSongs, excludedOperationIds, userInitiated, requiresWifiNetwork
        )
        val existingReusableOperationIds = effectiveExistingReusableOperationsBySongKey.values
            .map(DownloadExecutionRequest::operationId)
            .distinct()
        settleSupersededCancellationOperations(
            context = context.applicationContext,
            songKeys = distinctSongs.map(SongItem::stableKey),
            excludedOperationIds = waitingBatch.operationIds
        )
        val waitingOperationIds = waitingBatch.operationIds
        if (ManagedDownloadDirectoryMutationFence.isActive(context)) {
            return deferPageForDirectoryMutation(
                context, distinctSongs, waitingOperationIds, existingReusableOperationIds
            )
        }
        val waitingOperationMetadata = DownloadExecutionRoomStore.readOperationRequestMetadata(
            context = context,
            operationIds = waitingOperationIds.filterNot {
                it in waitingBatch.requestsByOperationId
            }
        )
        val waitingOperationIdentities = DownloadExecutionRoomStore.readOperationIdentities(
            context = context,
            operationIds = waitingOperationIds
        )
        val skippedSongKeys = linkedSetOf<String>()
        val promotableWaitingOperationIds = findPromotableWaitingOperations(
            waitingBatch, waitingOperationIds, waitingOperationMetadata, waitingOperationIdentities,
            skippedSongKeys
        )
        val promotedCount = recoveryStore.promoteWaitingStorageMutations(
            operationIds = promotableWaitingOperationIds
        )
        val candidateOperationIds = (
            existingReusableOperationIds + promotableWaitingOperationIds
            ).distinct()
        val candidateHeaders = DownloadExecutionRoomStore.readOperationHeaders(
            context = context,
            operationIds = candidateOperationIds
        )
        val operationIdsBySongKey = linkedMapOf<String, String>()
        val operationRequestsBySongKey = linkedMapOf<String, DownloadExecutionRequest>()
        effectiveExistingReusableOperationsBySongKey.forEach { (songKey, request) ->
            val header = candidateHeaders[request.operationId]
            if (
                header?.stableKey == songKey &&
                    header.state in REUSABLE_OPERATION_STATES +
                    IN_FLIGHT_OPERATION_STATES
            ) {
                operationIdsBySongKey[songKey] = request.operationId
                operationRequestsBySongKey[songKey] = request
            }
        }
        promotableWaitingOperationIds.forEach { operationId ->
            val directRequest = waitingBatch.requestsByOperationId[operationId]
            val stableKey = resolveBatchWaitingOperationStableKeyImpl(
                directRequest = directRequest,
                metadataStableKey = waitingOperationMetadata[operationId]?.stableKey,
                identityStableKey = waitingOperationIdentities[operationId]?.stableKey
            )
            val header = candidateHeaders[operationId]
            if (
                !stableKey.isNullOrBlank() &&
                    header?.stableKey == stableKey &&
                    header.state in REUSABLE_OPERATION_STATES +
                    IN_FLIGHT_OPERATION_STATES
            ) {
                operationIdsBySongKey[stableKey] = operationId
                directRequest?.let { request ->
                    operationRequestsBySongKey[stableKey] = request
                }
            } else if (!stableKey.isNullOrBlank()) {
                skippedSongKeys += stableKey
                NPLogger.w(
                    TAG,
                    "下载意图在存储变更期间不可提升，仅跳过该歌曲: " +
                        "operationId=$operationId, state=${header?.state}"
                )
            }
        }
        collectUnboundPageSongs(distinctSongs, operationIdsBySongKey, skippedSongKeys)
        return StagedPendingDownloadQueue(
            operationIds = distinctSongs.mapNotNull { song ->
                operationIdsBySongKey[song.stableKey()]
            }.distinct(),
            skippedSongKeys = skippedSongKeys,
            operationIdsBySongKey = operationIdsBySongKey,
            operationRequestsBySongKey = operationRequestsBySongKey
        ).also {
            NPLogger.d(
                TAG,
                "批量下载持久队列已一次性提升: " +
                    "requested=${distinctSongs.size}, " +
                    "promoted=$promotedCount, " +
                    "operations=${it.operationIds.size}, " +
                    "skipped=${it.skippedSongKeys.size}"
            )
        }
    }

    private fun collectUnboundPageSongs(
        distinctSongs: List<SongItem>,
        operationIdsBySongKey: Map<String, String>,
        skippedSongKeys: MutableSet<String>
    ) {
        distinctSongs.forEach { song ->
            val songKey = song.stableKey()
            if (songKey !in operationIdsBySongKey && songKey !in skippedSongKeys) {
                skippedSongKeys += songKey
            }
        }
    }

    private suspend fun findReusablePageOperations(
        context: Context,
        distinctSongs: List<SongItem>,
        excludedOperationIds: Set<String>,
        userInitiated: Boolean,
        requiresWifiNetwork: Boolean
    ): Map<String, DownloadExecutionRequest> {
        val existingReusableOperationsBySongKey = DownloadExecutionRoomStore
            .findReadableOperationsBySongKeys(
                context = context.applicationContext,
                songKeys = distinctSongs.map(SongItem::stableKey),
                states = REUSABLE_OPERATION_STATES,
                excludeUserStoppedOperations = true,
                excludedOperationIds = excludedOperationIds
            )
        // 用户再次点击下载时，复用的 QUEUED/RETRYABLE operation 也必须携带
        // 明确的重试意图，否则 post-core artifact 会被当成仅收尾任务，永远不进入真实传输
        return if (!userInitiated) {
            existingReusableOperationsBySongKey
        } else {
            val promoted = linkedMapOf<String, DownloadExecutionRequest>()
            for ((songKey, request) in existingReusableOperationsBySongKey) {
                promoted[songKey] = promoteUserInitiatedInFlightRequests(
                    context = context.applicationContext,
                    requests = listOf(request),
                    userInitiated = true,
                    requiresWifiNetwork = requiresWifiNetwork
                ).singleOrNull() ?: request
            }
            promoted
        }
    }

    private suspend fun deferPageForDirectoryMutation(
        context: Context,
        distinctSongs: List<SongItem>,
        waitingOperationIds: List<String>,
        existingReusableOperationIds: List<String>
    ): StagedPendingDownloadQueue {
        existingReusableOperationIds.forEach { operationId ->
            DownloadExecutionRoomStore.markWaitingForStorageMutation(
                context = context.applicationContext,
                operationId = operationId,
                errorCode = DIRECTORY_CHANGE_DOWNLOAD_DEFERRED_ERROR
            )
        }
        val allWaitingOperationIds = (
            waitingOperationIds + existingReusableOperationIds
            ).distinct().filter { operationId ->
                DownloadExecutionRoomStore.state(context, operationId) ==
                    WAITING_STORAGE_MUTATION_OPERATION_STATE
            }
        val waitingOperationIdentities = DownloadExecutionRoomStore
            .readOperationIdentities(
                context = context,
                operationIds = allWaitingOperationIds
            )
        val operationIdsBySongKey = waitingOperationIdentities.values
            .filter { identity ->
                identity.stableKey in distinctSongs.map(SongItem::stableKey)
            }
            .associate { identity -> identity.stableKey to identity.operationId }
        NPLogger.d(
            TAG,
            "下载目录迁移期间保留持久等待意图: waiting=${allWaitingOperationIds.size}"
        )
        return StagedPendingDownloadQueue(
            operationIds = allWaitingOperationIds,
            skippedSongKeys = emptySet(),
            operationIdsBySongKey = operationIdsBySongKey
        )
    }

    private fun findPromotableWaitingOperations(
        waitingBatch: DownloadRecoveryRoomStore.WaitingStorageMutationBatchResult,
        waitingOperationIds: List<String>,
        waitingOperationMetadata: Map<String, OperationRequestMetadata>,
        waitingOperationIdentities: Map<String, OperationIdentity>,
        skippedSongKeys: MutableSet<String>
    ): List<String> {
        return waitingOperationIds.filter { operationId ->
            val directRequest = waitingBatch.requestsByOperationId[operationId]
            val metadata = waitingOperationMetadata[operationId]
            val identityStableKey = waitingOperationIdentities[operationId]?.stableKey
            val stableKey = resolveBatchWaitingOperationStableKeyImpl(
                directRequest = directRequest,
                metadataStableKey = metadata?.stableKey,
                identityStableKey = identityStableKey
            )
            if (!isBatchWaitingOperationReadableImpl(
                    directRequest = directRequest,
                    metadataAvailable = metadata != null,
                    stableKey = stableKey,
                    identityStableKey = identityStableKey
                )
            ) {
                if (!stableKey.isNullOrBlank()) skippedSongKeys += stableKey
                NPLogger.w(
                    TAG,
                    "下载意图在提升前不可读，保留该歌曲等待恢复并继续同批其余任务: " +
                        "operationId=$operationId, stableKey=$stableKey, " +
                        "directRequest=${directRequest != null}, " +
                        "metadata=${metadata != null}, " +
                        "identityStableKey=$identityStableKey"
                )
                false
            } else {
                true
            }
        }
    }

    suspend fun settleSupersededCancellationOperations(
        context: Context,
        songKeys: Collection<String>,
        excludedOperationIds: Collection<String>
    ) {
        val boundaries = songKeys.mapNotNull { songKey ->
            downloadCancellation.snapshotCutoff(songKey)
                ?.let { cutoff ->
                    CancellationBoundary(
                        stableKey = songKey,
                        createdAtMsAtMost = cutoff
                    )
                }
        }
        if (boundaries.isEmpty()) return
        runCatching {
            DownloadExecutionRoomStore.requestCancelForStableKeysBefore(
                context = context,
                boundaries = boundaries,
                excludedOperationIds = excludedOperationIds
            )
        }.onFailure { error ->
            NPLogger.w(
                TAG,
                "替代 operation 落库后旧取消边界未立即收敛，保留重试凭据: " +
                    "songs=${boundaries.size}, error=${error.message}",
                error
            )
        }
    }

    suspend fun promoteUserInitiatedInFlightRequests(
        context: Context,
        requests: List<DownloadExecutionRequest>,
        userInitiated: Boolean,
        requiresWifiNetwork: Boolean? = null
    ): List<DownloadExecutionRequest> {
        if (!userInitiated || requests.isEmpty()) return requests
        var promotedCount = 0
        val promotedRequests = requests.map { request ->
            if (request.userInitiated) {
                request
            } else {
                val promoted = DownloadExecutionRoomStore.promoteUserInitiatedOperation(
                    context = context,
                    operationId = request.operationId,
                    stableKey = request.song.stableKey(),
                    requiresWifiNetwork = requiresWifiNetwork
                )?.also { promotedCount++ }
                // promotion 与宿主保存可能交错；失败时优先读取最新 durable payload，
                // 避免把调用前的 userInitiated=false 再写回去
                promoted ?: DownloadExecutionRoomStore.read(
                    context = context,
                    operationId = request.operationId
                )?.takeIf { latest ->
                    latest.song.stableKey() == request.song.stableKey()
                } ?: request
            }
        }
        if (promotedCount > 0) {
            NPLogger.d(
                TAG,
                "已提升用户重试意图并复用执行中 operation: promoted=$promotedCount"
            )
            // 宿主可能在提升前已经读过旧 payload。唤醒共享泵，让它在当前
            // execution 结束后立刻用最新 userInitiated 意图重新接管，而不是
            // 等待下一次网络事件或固定重试窗口。
            port.wakeDownloadExecutionPump(
                context = context.applicationContext,
                reason = "user_retry_intent_promoted"
            )
        }
        return promotedRequests
    }

    suspend fun promoteWaitingStorageMutationsForRecovery(
        context: Context,
        admissionTicket: Long? = downloadAdmissionGate.openTicketOrNull(),
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Int {
        val appContext = context.applicationContext
        if (
            ManagedDownloadDirectoryMutationFence.isActive(appContext) ||
            ManagedDownloadMigrationWorker.hasPersistedMigrationRecoveryFast(appContext) ||
            PersistentDownloadedSongDeleteIntentStore.hasPending(appContext)
        ) {
            return 0
        }
        val capturedAdmissionTicket = admissionTicket ?: run {
            NPLogger.d(TAG, "清空期间跳过恢复存储变更等待意图")
            return 0
        }
        if (!isDownloadAdmissionTicketCurrent(appContext, capturedAdmissionTicket)) {
            return 0
        }
        try {
            val rehomeAdmitted = admitDownloadMutation(appContext, capturedAdmissionTicket) {
                DownloadExecutionRoomStore.rehomeActiveOperationsToCurrentLibrary(appContext, database)
            }
            if (!rehomeAdmitted) {
                return 0
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "恢复目录迁移等待意图前重绑定失败，保留 operation 待下次重试: " +
                    error.message,
                error
            )
        }
        val recoveryStore = DownloadRecoveryRoomStore(appContext, database)
        val waitingEntries = recoveryStore.listWaitingStorageMutations()
        if (waitingEntries.isEmpty()) {
            return 0
        }
        var promotedCount = 0
        val admitted = admitDownloadMutation(appContext, capturedAdmissionTicket) {
            waitingEntries.forEach { entry ->
                if (downloadedSongDeletes.isDeleting(entry.request.song.stableKey())) {
                    return@forEach
                }
                if (
                    recoveryStore.promoteWaitingStorageMutation(
                        operationId = entry.request.operationId,
                        stableKey = entry.request.song.stableKey()
                    )
                ) {
                    promotedCount += 1
                }
            }
        }
        if (admitted && promotedCount > 0) {
            NPLogger.d(
                TAG,
                "恢复存储变更等待下载意图: promoted=$promotedCount, " +
                    "waiting=${waitingEntries.size}"
            )
        }
        return promotedCount
    }
}

internal interface DownloadAdmissionPort {
    suspend fun recoverPendingAudioWritesFromRoot(context: Context, admissionTicket: Long)

    suspend fun recoverUnfinalizedPublishedAudioFromRoot(context: Context, admissionTicket: Long)

    fun recoverPendingDownloadsForNetworkRestored(context: Context, reason: String)

    fun wakeDownloadExecutionPump(context: Context, reason: String): Boolean
}
