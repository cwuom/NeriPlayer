package moe.ouom.neriplayer.core.download.execution.persistence

import moe.ouom.neriplayer.core.download.execution.persistence.batch.DownloadExecutionRoomBatchLifecycle
import moe.ouom.neriplayer.core.download.execution.persistence.batch.DownloadExecutionRoomBatchStore
import moe.ouom.neriplayer.core.download.execution.persistence.recovery.DownloadExecutionRoomPostCoreRetryStore
import moe.ouom.neriplayer.core.download.execution.persistence.recovery.DownloadExecutionRoomRecoveryStore
import moe.ouom.neriplayer.core.download.execution.persistence.recovery.clearUserStopForStableKeysInRoom
import android.content.Context
import androidx.annotation.VisibleForTesting
import moe.ouom.neriplayer.core.download.execution.recovery.DownloadArtifactRecoveryAdmission
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchEntity
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberEntity
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection

internal object DownloadExecutionRoomStore {
    private val networkPolicyCache = DownloadExecutionNetworkPolicyCache()

    private val access = DownloadExecutionRoomAccess(networkPolicyCache)
    private val reads = DownloadExecutionRoomReadStore(access, networkPolicyCache)
    private val status = DownloadExecutionRoomStatusStore(access)
    private val cancellation = DownloadExecutionRoomCancellationStore(access, reads, networkPolicyCache)
    private val cancellationRequests = DownloadExecutionRoomCancellationRequests(cancellation)
    private val admissions = DownloadExecutionRoomHostAdmissionStore(access)
    private val batches = DownloadExecutionRoomBatchStore(access, networkPolicyCache)
    private val writes = DownloadExecutionRoomWriteStore(access, networkPolicyCache, batches)
    private val batchLifecycle = DownloadExecutionRoomBatchLifecycle(access, writes)
    private val recovery = DownloadExecutionRoomRecoveryStore(access)
    private val postCore = DownloadExecutionRoomPostCoreRetryStore(access)
    private val settlement = DownloadExecutionRoomBatchSettlement()
    private val artifactRecovery = DownloadArtifactRecoveryAdmission()
    private val roomJournal = RoomDownloadExecutionOperationJournal(reads, writes, cancellation, cancellationRequests, status, recovery, admissions)

    suspend fun upsert(
        context: Context,
        request: DownloadExecutionRequest,
        state: String,
        queueOrder: Int = 0,
        createdAtMs: Long? = null,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ) =
        writes.upsertImpl(context, request, state, queueOrder, createdAtMs, database)

    suspend fun releaseStoppedOperationToWifi(context: Context, request: DownloadExecutionRequest, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        writes.releaseStoppedOperationToWifiImpl(context, request, database)

    // facade 保持既有调用面，读取、取消和状态查询分别由独立 store 承担
    suspend fun read(context: Context, operationId: String, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        reads.read(context, operationId, database)

    suspend fun readOperationSnapshots(context: Context, operationIds: Collection<String>, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        reads.readOperationSnapshots(context, operationIds, database)

    suspend fun readOperationHeaders(context: Context, operationIds: Collection<String>, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        reads.readOperationHeaders(context, operationIds, database)

    suspend fun readOperationRequestMetadata(context: Context, operationIds: Collection<String>, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        reads.readOperationRequestMetadata(context, operationIds, database)

    suspend fun readLatestOperationNetworkPoliciesForStableKeys(context: Context, stableKeys: Collection<String>, states: List<String>, excludeUserStoppedOperations: Boolean = true, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        reads.readLatestOperationNetworkPoliciesForStableKeys(context, stableKeys, states, excludeUserStoppedOperations, database)

    suspend fun readLatestOperationNetworkPoliciesByStatesAnyLibrary(context: Context, states: List<String>, excludeUserStoppedOperations: Boolean = true, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        reads.readLatestOperationNetworkPoliciesByStatesAnyLibrary(context, states, excludeUserStoppedOperations, database)

    suspend fun promoteWaitingStorageMutations(context: Context, operationIds: Collection<String>, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        reads.promoteWaitingStorageMutations(context, operationIds, database)

    suspend fun readOperationIdentities(context: Context, operationIds: Collection<String>, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        reads.readOperationIdentities(context, operationIds, database)

    suspend fun checkpointProgress(context: Context, operationId: String, stableKey: String, attemptId: Long?, bytesWritten: Long, totalBytes: Long?, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        reads.checkpointProgress(context, operationId, stableKey, attemptId, bytesWritten, totalBytes, database)

    suspend fun readProgressCheckpoint(context: Context, operationId: String, stableKey: String, attemptId: Long?, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        reads.readProgressCheckpoint(context, operationId, stableKey, attemptId, database)

    suspend fun listByState(context: Context, state: String, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        reads.listByState(context, state, database)

    suspend fun countByStates(context: Context, states: List<String>, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        reads.countByStates(context, states, database)

    suspend fun listSchedulableForPumpPage(context: Context, afterCursor: DownloadExecutionPumpCursor?, limit: Int, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context), nowMs: Long = System.currentTimeMillis()) =
        reads.listSchedulableForPumpPage(context, afterCursor, limit, database, nowMs)

    suspend fun listByStates(context: Context, states: List<String>, excludeUserStoppedOperations: Boolean = false, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        reads.listByStates(context, states, excludeUserStoppedOperations, database)

    suspend fun listByStatesAnyLibrary(context: Context, states: List<String>, excludeUserStoppedOperations: Boolean = false, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        reads.listByStatesAnyLibrary(context, states, excludeUserStoppedOperations, database)

    fun hasAnyByStatesAnyLibrary(context: Context, states: List<String>, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        reads.hasAnyByStatesAnyLibrary(context, states, database)

    suspend fun rehomeActiveOperationsToCurrentLibrary(context: Context, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        reads.rehomeActiveOperationsToCurrentLibrary(context, database)

    suspend fun listProgressEntries(context: Context, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        reads.listProgressEntries(context, database)

    suspend fun listProgressEntriesAnyLibrary(context: Context, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        reads.listProgressEntriesAnyLibrary(context, database)

    suspend fun rehomeOperationToCurrentLibrary(context: Context, operationId: String, stableKey: String, states: List<String> = ACTIVE_OPERATION_STATES, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        reads.rehomeOperationToCurrentLibrary(context, operationId, stableKey, states, database)

    suspend fun listCancellationCandidates(context: Context, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.listCancellationCandidates(context, database)

    suspend fun listAllOperationIds(context: Context, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.listAllOperationIds(context, database)

    suspend fun listAllOperationIdentities(context: Context, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.listAllOperationIdentities(context, database)

    suspend fun listCancellationCandidatesAnyLibrary(context: Context, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.listCancellationCandidatesAnyLibrary(context, database)

    suspend fun findUserCancellationOperationIdsForSong(context: Context, songKey: String, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context), createdAtMsAtMost: Long? = null) =
        cancellation.findUserCancellationOperationIdsForSong(context, songKey, database, createdAtMsAtMost)

    suspend fun listCancellationIdentitiesAnyLibrary(context: Context, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.listCancellationIdentitiesAnyLibrary(context, database)

    suspend fun listOperationIdentitiesForStableKeys(context: Context, stableKeys: Collection<String>, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.listOperationIdentitiesForStableKeys(context, stableKeys, database)

    suspend fun dismissFailedProgressOperations(context: Context, stableKeys: Collection<String>, updatedBeforeMs: Long = System.currentTimeMillis(), database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.dismissFailedProgressOperations(context, stableKeys, updatedBeforeMs, database)

    suspend fun requestCancelAll(context: Context, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.requestCancelAll(context, database)

    suspend fun requestCancelAllFast(context: Context, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.requestCancelAllFast(context, database)

    suspend fun requestCancelForStableKeysFast(context: Context, stableKeys: Collection<String>, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.requestCancelForStableKeysFast(context, stableKeys, database)

    suspend fun requestCancelOperations(context: Context, operationIds: Collection<String>, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.requestCancelOperations(context, operationIds, database)

    suspend fun requestCancelOperationsFast(context: Context, operationIds: Collection<String>, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.requestCancelOperationsFast(context, operationIds, database)

    suspend fun finalizeRequestedCancellations(context: Context, operationIds: Collection<String>, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.finalizeRequestedCancellations(context, operationIds, database)

    suspend fun deleteByStateAndStableKeys(context: Context, state: String, stableKeys: List<String>, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.deleteByStateAndStableKeys(context, state, stableKeys, database)

    suspend fun deleteByState(context: Context, state: String, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.deleteByState(context, state, database)

    suspend fun pruneTerminalOperations(context: Context, cutoffMs: Long, limit: Int, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.pruneTerminalOperations(context, cutoffMs, limit, database)

    suspend fun findOperationIdForSong(context: Context, songKey: String, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context), states: List<String> = ACTIVE_OPERATION_STATES) =
        cancellation.findOperationIdForSong(context, songKey, database, states)

    suspend fun findOperationIdsForSong(context: Context, songKey: String, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context), states: List<String> = CANCELLATION_CANDIDATE_OPERATION_STATES, createdAtMsAtMost: Long? = null) =
        cancellation.findOperationIdsForSong(context, songKey, database, states, createdAtMsAtMost)

    suspend fun findReadableOperationIdForSong(context: Context, songKey: String, states: List<String>, excludeUserCancelledStops: Boolean = false, excludeUserStoppedOperations: Boolean = false, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.findReadableOperationIdForSong(context, songKey, states, excludeUserCancelledStops, excludeUserStoppedOperations, database)

    suspend fun findReadableOperationsBySongKeys(context: Context, songKeys: Collection<String>, states: List<String>, excludeUserCancelledStops: Boolean = false, excludeUserStoppedOperations: Boolean = false, excludedOperationIds: Collection<String> = emptySet(), database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.findReadableOperationsBySongKeys(context, songKeys, states, excludeUserCancelledStops, excludeUserStoppedOperations, excludedOperationIds, database)

    suspend fun rehydrateMalformedReusableOperation(context: Context, song: SongItem, userInitiated: Boolean, requiresWifiNetwork: Boolean, updatedAtMs: Long, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.rehydrateMalformedReusableOperation(context, song, userInitiated, requiresWifiNetwork, updatedAtMs, database)

    suspend fun rehydrateMalformedReusableOperations(context: Context, songs: Collection<SongItem>, userInitiated: Boolean, requiresWifiNetwork: Boolean, updatedAtMs: Long, downloadAudioQuality: DownloadAudioQualitySelection? = null, excludedOperationIds: Collection<String> = emptySet(), database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        cancellation.rehydrateMalformedReusableOperations(context, songs, userInitiated, requiresWifiNetwork, updatedAtMs, downloadAudioQuality, excludedOperationIds, database)

    suspend fun isStopped(context: Context, operationId: String) =
        status.isStopped(context, operationId)

    suspend fun isUserCancellationRequested(context: Context, operationId: String) =
        status.isUserCancellationRequested(context, operationId)

    suspend fun isExplicitResumePending(context: Context, operationId: String, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        status.isExplicitResumePending(context, operationId, database)

    suspend fun isExecutionOwned(context: Context, operationId: String, stableKey: String, database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)) =
        status.isExecutionOwned(context, operationId, stableKey, database)

    suspend fun stoppedSongKeys(context: Context) =
        status.stoppedSongKeys(context)

    suspend fun updateState(
        context: Context,
        operationId: String,
        state: String,
        errorCode: String? = null,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis(),
        expectedAttemptId: Long? = null,
        retryNotBeforeMs: Long? = null
    ): Boolean =
        writes.updateStateImpl(context, operationId, state, errorCode, database, nowMs, expectedAttemptId, retryNotBeforeMs)

    suspend fun recordPostCoreRetryFailure(
        context: Context,
        operationId: String,
        stableKey: String,
        expectedAttemptId: Long?,
        errorCode: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis(),
        retryNotBeforeMs: Long? = null
    ): PostCoreRetryRecord? =
        postCore.recordPostCoreRetryFailureImpl(operationId, stableKey, expectedAttemptId, errorCode, database, nowMs, retryNotBeforeMs)

    suspend fun markPostCoreRetryExhausted(
        context: Context,
        operationId: String,
        stableKey: String,
        expectedAttemptId: Long?,
        minimumRetryCount: Int,
        errorCode: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Boolean =
        postCore.markPostCoreRetryExhaustedImpl(operationId, stableKey, expectedAttemptId, minimumRetryCount, errorCode, database, nowMs)

    suspend fun repairPrematurePostCoreBatchCompletions(
        context: Context,
        operationIds: Collection<String>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int =
        postCore.repairPrematurePostCoreBatchCompletionsImpl(operationIds, database, nowMs)

    /**
     * 已有可播放音频时，把仍处于传输前/传输中的 operation 原子收口
     *
     * 直接命中缓存不能只删除 transient task，否则执行宿主会把 RUNNING 行再次
     * 解释为 Retry。这里同时校验 operation、stableKey、payload attempt 和版本，
     * 并在同一事务内推进批次成员；等待目录变更或已跨过 Core Commit 的状态不走此捷径
     */
    suspend fun markAlreadyDownloadedCompleted(
        context: Context,
        operationId: String,
        stableKey: String,
        expectedAttemptId: Long? = null,
        errorCode: String = "DOWNLOAD_ALREADY_PRESENT",
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Boolean =
        writes.markAlreadyDownloadedCompletedImpl(context, operationId, stableKey, expectedAttemptId, errorCode, database, nowMs)

    /**
     * 旧版本可能先把任务写成完成态，再留下 pending 音频
     * 只有调用方已经确认物理引用仍是 pending 时，才允许重新打开收尾入口
     */
    suspend fun reopenCorePublicationRecovery(
        context: Context,
        operationId: String,
        stableKey: String,
        errorCode: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean =
        writes.reopenCorePublicationRecoveryImpl(context, operationId, stableKey, errorCode, database)

    /**
     * 旧版本可能留下 core 状态但没有持久音频引用
     * 只有 artifact 已由同一 operation 重新取得 lease 时才允许回到传输阶段
     */
    suspend fun reopenMissingPostCoreArtifactForFreshTransfer(
        context: Context,
        operationId: String,
        stableKey: String,
        expectedAttemptId: Long?,
        errorCode: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean =
        writes.reopenMissingPostCoreArtifactForFreshTransferImpl(context, operationId, stableKey, expectedAttemptId, errorCode, database)

    suspend fun markScheduleRejectedRetryable(
        context: Context,
        operationId: String,
        stableKey: String,
        errorCode: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Boolean =
        writes.markScheduleRejectedRetryableImpl(context, operationId, stableKey, errorCode, database, nowMs)

    suspend fun markWaitingForStorageMutation(
        context: Context,
        operationId: String,
        errorCode: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean =
        writes.markWaitingForStorageMutationImpl(context, operationId, errorCode, database)

    /**
     * 调用方确认存储变更和清空栅栏都已收敛后，才提升用户意图
     */
    suspend fun promoteWaitingStorageMutation(
        context: Context,
        operationId: String,
        stableKey: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean =
        writes.promoteWaitingStorageMutationImpl(context, operationId, stableKey, database)

    suspend fun markStagingPrepared(
        context: Context,
        operationId: String,
        stableKey: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean =
        writes.markStagingPreparedImpl(context, operationId, stableKey, database)

    suspend fun rebindArtifactLeaseForRecovery(
        context: Context,
        operationId: String,
        stableKey: String,
        expectedArtifactLeaseId: String,
        recoveryArtifactLeaseId: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean =
        writes.rebindArtifactLeaseForRecoveryImpl(context, operationId, stableKey, expectedArtifactLeaseId, recoveryArtifactLeaseId, database)

    /** 用户重新点击下载时，只提升可恢复 operation 的意图，不重置租约或进度 */
    suspend fun promoteUserInitiatedOperation(
        context: Context, operationId: String, stableKey: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        requiresWifiNetwork: Boolean? = null
    ): DownloadExecutionRequest? =
        writes.promoteUserInitiatedOperationImpl(context, operationId, stableKey, requiresWifiNetwork, database)

    /** 为没有进度身份的旧记录持久化新生成的尝试编号 */
    suspend fun ensureAttemptId(
        context: Context,
        operationId: String,
        stableKey: String,
        attemptId: Long,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean =
        writes.ensureAttemptIdImpl(context, operationId, stableKey, attemptId, database)

    suspend fun state(context: Context, operationId: String): String? =
        status.state(context, operationId)

    suspend fun tryStart(
        context: Context,
        operationId: String,
        allowExistingRunning: Boolean = false,
        currentNetworkGeneration: Long? = null,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Boolean =
        writes.tryStartImpl(context, operationId, allowExistingRunning, currentNetworkGeneration, database, nowMs)

    suspend fun requestCancel(context: Context, operationId: String): Boolean =
        cancellationRequests.requestCancelImpl(context, operationId)

    suspend fun requestCancel(
        context: Context,
        operationId: String,
        database: NeriUserDataDatabase,
        updatedAtMs: Long = System.currentTimeMillis()
    ): Boolean =
        cancellationRequests.requestCancelImpl(context, operationId, database, updatedAtMs)

    /** 在新请求落库后，按取消时刻原子标记仍残留的旧 operation */
    suspend fun requestCancelForStableKeysBefore(
        context: Context,
        boundaries: Collection<CancellationBoundary>,
        excludedOperationIds: Collection<String> = emptySet(),
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Set<String> =
        cancellationRequests.requestCancelForStableKeysBeforeImpl(context, boundaries, excludedOperationIds, database)

    suspend fun purgeCancelled(
        context: Context,
        stableKeys: Collection<String>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ) =
        cancellationRequests.purgeCancelledImpl(context, stableKeys, database)

    /** 按固定 operation 身份清理取消终态，避免删除替代请求的取消凭据 */
    suspend fun purgeCancelledOperationIds(
        context: Context,
        operationIds: Collection<String>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Int =
        cancellationRequests.purgeCancelledOperationIdsImpl(context, operationIds, database)

    suspend fun purgeAllCancelled(
        context: Context,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ) =
        cancellation.purgeAllCancelled(context, database)

    /**
     * 只有宿主和提交工作都完全停止后，才删除清空快照
     */
    suspend fun purgeFullyClearedOperations(
        context: Context,
        operationIds: Collection<String>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Int =
        cancellation.purgeFullyClearedOperations(context, operationIds, database)

    /**
     * 为当前进程预留一个系统宿主交接槽位，不把所有持久排队记录都当成活动任务
     */
    suspend fun tryAcquireHostAdmission(
        context: Context,
        operationId: String,
        capacity: Int,
        nowMs: Long = System.currentTimeMillis(),
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean =
        admissions.tryAcquireHostAdmissionImpl(context, operationId, capacity, nowMs, database)

    suspend fun releaseHostAdmission(
        context: Context,
        operationId: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ) =
        admissions.releaseHostAdmission(context, operationId, database)

    suspend fun releaseHostAdmissions(
        context: Context,
        operationIds: Collection<String>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ) =
        admissions.releaseHostAdmissionsImpl(context, operationIds, database)

    suspend fun currentHostAdmissionCount(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Int =
        admissions.currentHostAdmissionCountImpl(context, nowMs, database)

    suspend fun markCoreCommitted(
        context: Context,
        operationId: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean =
        recovery.markCoreCommittedImpl(context, operationId, database)

    /** Creates one durable user-selection snapshot and all of its members atomically. */
    suspend fun createBatchSnapshot(
        context: Context,
        songs: Collection<SongItem>,
        initiallyCompletedSongKeys: Set<String> = emptySet(),
        clearEpoch: Long = 0L,
        networkGeneration: Long? = null,
        nowMs: Long = System.currentTimeMillis(),
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): DownloadBatchIdentity =
        batches.createBatchSnapshotImpl(context, songs, initiallyCompletedSongKeys, clearEpoch, networkGeneration, nowMs, database)

    /** Compatibility overload used by migration fixtures and focused tests. */
    suspend fun createBatchSnapshot(
        context: Context,
        batch: DownloadBatchEntity,
        members: List<DownloadBatchMemberEntity>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ) =
        batches.createBatchSnapshot(context, batch, members, database)

    suspend fun readOpenBatchSnapshots(
        context: Context,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): List<DownloadBatchRecoverySnapshot> =
        batches.readOpenBatchSnapshotsImpl(context, database)

    /** 按批次成员捕获网络策略作用域，避免使用 stableKey 扫描所有批次。 */
    suspend fun findOpenBatchIdentitiesForStableKeys(
        context: Context,
        stableKeys: Collection<String>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): List<DownloadBatchIdentity> =
        batches.findOpenBatchIdentitiesForStableKeysImpl(context, stableKeys, database)

    /** 按已捕获身份读取仍会被批次围栏阻塞的成员键 */
    suspend fun findPendingStableKeysForOpenBatches(
        context: Context,
        identities: Collection<DownloadBatchIdentity>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Set<String> =
        batches.findPendingStableKeysForOpenBatchesImpl(context, identities, database)

    /** 在一个 Room 事务内绑定一页实际 attempt，避免批量启动逐成员提交造成空窗 */
    suspend fun bindBatchMemberOperations(
        context: Context,
        identity: DownloadBatchIdentity,
        bindings: Collection<BatchMemberBinding>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int =
        batches.bindBatchMemberOperationsImpl(context, identity, bindings, database, nowMs)

    /** 把一批已存在的 operation 绑定到批次，保留旧 operation 的身份并避免覆盖别的批次 */
    suspend fun attachBatchIdentity(
        context: Context,
        identity: DownloadBatchIdentity,
        requests: Collection<DownloadExecutionRequest>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int =
        batches.attachBatchIdentityImpl(context, identity, requests, database, nowMs)

    /** 已有音频被重新排入传输时，撤销创建批次时的初始完成标记 */
    /** 一页清除重新传输前的初始完成标记，保持批量选择的事务边界 */
    suspend fun prepareBatchMembersForTransfer(
        context: Context,
        identity: DownloadBatchIdentity,
        stableKeys: Collection<String>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int =
        batches.prepareBatchMembersForTransferImpl(context, identity, stableKeys, database, nowMs)

    suspend fun markBatchMemberTerminal(
        context: Context,
        identity: DownloadBatchIdentity,
        stableKey: String,
        operationId: String,
        attemptId: Long?,
        terminalBits: Int,
        fractionMilli: Int = 1000,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): BatchMemberMutation =
        batches.markBatchMemberTerminalImpl(context, identity, stableKey, operationId, attemptId, terminalBits, fractionMilli, database, nowMs)

    /** 依据 operation 身份更新所有引用该 operation 的批次成员；有 attempt 时继续精确匹配 */
    suspend fun updateBatchMembersForOperation(
        context: Context,
        operationId: String,
        stableKey: String,
        attemptId: Long?,
        fractionMilli: Int,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int =
        batchLifecycle.updateBatchMembersForOperationImpl(context, operationId, stableKey, attemptId, fractionMilli, database, nowMs)

    suspend fun markBatchMembersForOperation(
        context: Context,
        operationId: String,
        stableKey: String,
        attemptId: Long?,
        terminalBits: Int,
        fractionMilli: Int = 0,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int =
        batches.markBatchMembersForOperationImpl(context, operationId, stableKey, attemptId, terminalBits, fractionMilli, database, nowMs)

    /** 把开放批次中 operation 已不可推进的成员收口为终态，返回本次实际写入的成员 */
    suspend fun settleOpenBatchMembersWithSettledOperations(
        context: Context,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): List<DownloadBatchMemberSettlement> =
        settlement.settleOpenBatchMembersWithSettledOperationsImpl(context, database, nowMs)

    suspend fun readBatchMemberTerminals(
        context: Context,
        identity: DownloadBatchIdentity,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Map<String, Int>? =
        settlement.readBatchMemberTerminalsImpl(context, identity, database)

    /** operation 身份未知时按 stableKey/attempt 查找成员，仍由 CAS 过滤迟到回调 */
    /**
     * 在持久清空 fence 已激活后，以 clearEpoch 为边界捕获旧批次并设置 CLEARING
     *
     * 成员取消和批次状态写入同一事务，晚到的 operation 回调会被 DAO 的 CLEARING CAS 拒绝
     */
    suspend fun beginBatchClear(
        context: Context,
        clearEpoch: Long,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): DownloadBatchClearCapture =
        batchLifecycle.beginBatchClearImpl(context, clearEpoch, database, nowMs)

    /** 将已捕获的 CLEARING 批次原子收敛到 CANCELLED，允许恢复重试幂等调用。 */
    suspend fun finalizeBatchClear(
        context: Context,
        identities: Collection<DownloadBatchIdentity>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Boolean =
        batchLifecycle.finalizeBatchClearImpl(context, identities, database, nowMs)

    suspend fun markBatchMembersCancelled(
        context: Context,
        identity: DownloadBatchIdentity,
        stableKeys: Collection<String>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int =
        batchLifecycle.markBatchMembersCancelledImpl(context, identity, stableKeys, database, nowMs)

    suspend fun markAllOpenBatchesCancelled(
        context: Context,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int =
        batchLifecycle.markAllOpenBatchesCancelledImpl(context, database, nowMs)

    /** 网络策略等待必须落在批次状态中，进程重启后才能继续等待或恢复。 */
    suspend fun markBatchesNetworkWaiting(
        context: Context,
        stableKeys: Collection<String>,
        networkGeneration: Long,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int =
        batchLifecycle.markBatchesNetworkWaitingImpl(context, stableKeys, networkGeneration, database, nowMs)

    /** 仅按已捕获批次身份写网络等待，避免同 stableKey 的不同批次互相污染 */
    suspend fun markBatchesNetworkWaiting(
        context: Context,
        identities: Collection<DownloadBatchIdentity>,
        networkGeneration: Long,
        expectedNetworkGeneration: Long?,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int =
        batchLifecycle.markBatchesNetworkWaitingImpl(context, identities, networkGeneration, expectedNetworkGeneration, database, nowMs)

    /** 旧 stableKey 入口不再允许空集合，避免一次恢复清除所有批次。 */
    /** 按已捕获身份清除网络等待，并在事务内读取每个批次的期望代次。 */
    /** 已确认 WIFI 时原子解除所有不晚于当前网络代次的开放批次网络围栏 */
    suspend fun clearAllOpenBatchNetworkPolicyFences(
        context: Context,
        networkGeneration: Long,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int =
        batchLifecycle.clearAllOpenBatchNetworkPolicyFencesImpl(context, networkGeneration, database, nowMs)

    /** 用户确认只允许请求中捕获的批次在同一网络代际使用移动数据 */
    suspend fun allowBatchesMobileData(
        context: Context,
        identities: Collection<DownloadBatchIdentity>,
        expectedNetworkGeneration: Long,
        networkGeneration: Long,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int =
        batchLifecycle.allowBatchesMobileDataImpl(context, identities, expectedNetworkGeneration, networkGeneration, database, nowMs)

    suspend fun markInitialBatchMembersCompleted(
        context: Context,
        identity: DownloadBatchIdentity,
        stableKeys: Collection<String>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int =
        batchLifecycle.markInitialBatchMembersCompletedImpl(context, identity, stableKeys, database, nowMs)

    /** 失败重试时重新确认提交边界，不把取消或停止的 operation 重新变成可执行任务 */
    suspend fun reconcileCoreCommitJournal(
        context: Context,
        operationId: String,
        stableKey: String? = null,
        expectedAttemptId: Long? = null,
        coreMetadataDurable: Boolean = false,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): CoreCommitJournalRecovery =
        recovery.reconcileCoreCommitJournalImpl(context, operationId, stableKey, expectedAttemptId, coreMetadataDurable, database)

    suspend fun markCommitting(context: Context, operationId: String): Boolean =
        recovery.markCommittingImpl(context, operationId)

    suspend fun markStopped(context: Context, operationId: String): Boolean =
        recovery.markStopped(context, operationId)

    /** 进程退出后释放旧宿主租约并恢复用户发起的下载 */
    suspend fun markUserRequestedProcessExitOperations(
        context: Context,
        entries: Collection<StateEntry>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Set<String> =
        recovery.markUserRequestedProcessExitOperationsImpl(context, entries, database)

    /**
     * 回收上一个进程遗留的传输态和未确认提交态
     *
     * RUNNING 和 COMMITTING 不属于共享泵查询状态，不能依赖目录扫描或退出原因才恢复
     * 当前进程已持有宿主令牌的行不会被改动，提交后的状态也不会被降级
     */
    suspend fun requeueOrphanedRunningOperations(
        context: Context,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Set<String> =
        recovery.requeueOrphanedRunningOperationsImpl(context, database)

    /** 冷启动时把上个进程的普通退避任务重新放回可立即消费的队列 */
    suspend fun rearmRetryableOperationsAfterProcessRestart(
        context: Context,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Set<String> =
        recovery.rearmRetryableOperationsAfterProcessRestartImpl(context, database)

    /** 已确认新的执行机会时清除旧退避截止时间，让共享泵立即接管 */
    suspend fun clearRetryDeadlinesForImmediateRecovery(
        context: Context,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Set<String> =
        recovery.clearRetryDeadlinesForImmediateRecoveryImpl(database)

    suspend fun clearUserStopForStableKeys(
        context: Context,
        stableKeys: Collection<String>
    ): Boolean =
        clearUserStopForStableKeysInRoom(context, stableKeys)

    suspend fun clearUserStopForFreshStart(
        context: Context,
        stableKeys: Collection<String>
    ): Boolean =
        recovery.clearUserStopForFreshStartImpl(context, stableKeys)

    suspend fun prepareExplicitResume(
        context: Context,
        operationId: String,
        stableKey: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean =
        recovery.prepareExplicitResumeImpl(context, operationId, stableKey, database)

    suspend fun prepareExplicitResumesForStableKeys(
        context: Context,
        stableKeys: Collection<String>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Int =
        recovery.prepareExplicitResumesForStableKeysImpl(context, stableKeys, database)

    suspend fun restoreExplicitStop(
        context: Context,
        operationId: String,
        stableKey: String,
        errorCode: String,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean =
        recovery.restoreExplicitStopImpl(context, operationId, stableKey, errorCode, database)

    suspend fun delete(context: Context, operationId: String) =
        writes.delete(context, operationId)

    fun createOperationStore(): DownloadExecutionOperationStore =
        DownloadExecutionOperationStore { roomJournal }

    suspend fun readPostCoreRecoveryEntries(
        context: Context,
        ids: Collection<String>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): List<StateEntry> = reads.readPostCoreRecoveryEntries(context, ids, database)

    suspend fun isArtifactRecoveryAllowed(
        context: Context,
        operationId: String?,
        respectRetryDeadline: Boolean = true,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = artifactRecovery.isArtifactRecoveryAllowed(context, operationId, respectRetryDeadline, database, nowMs)

    @VisibleForTesting
    internal fun clearNetworkPoliciesForTesting() = networkPolicyCache.clear()

    @VisibleForTesting
    internal fun readCachedNetworkPolicyForTesting(operationId: String): Boolean? =
        networkPolicyCache.get(operationId)
}
