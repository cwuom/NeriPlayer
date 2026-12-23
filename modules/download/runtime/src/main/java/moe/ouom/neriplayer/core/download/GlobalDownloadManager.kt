package moe.ouom.neriplayer.core.download

import moe.ouom.neriplayer.core.download.manager.runtime.startAllowedByMods
import moe.ouom.neriplayer.core.download.manager.wiring.DownloadRuntimeDependencies
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadOptimisticCatalogEntry
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.admission.DownloadClearVisibility
import moe.ouom.neriplayer.core.download.artifact.*
import moe.ouom.neriplayer.core.download.artifact.DownloadCorePublicationCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactClaim
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongBuilder
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogIndex
import moe.ouom.neriplayer.core.download.catalog.DownloadedSongCatalogStore
import moe.ouom.neriplayer.core.download.catalog.buildDownloadedSongCatalogIndex
import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadArtifactPlanner
import moe.ouom.neriplayer.core.download.enrichment.AssetEnrichmentCoordinator
import moe.ouom.neriplayer.core.download.generation.DownloadRequestGenerationTracker
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.manager.admission.*
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.admission.GlobalDownloadManagerAdmissionPort
import moe.ouom.neriplayer.core.download.manager.batch.*
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchPresentation
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearProgress
import moe.ouom.neriplayer.core.download.manager.batch.DownloadNetworkPolicyPause
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchMemberSettlement
import moe.ouom.neriplayer.core.download.manager.batch.cancellation.DownloadCancellationRecovery
import moe.ouom.neriplayer.core.download.manager.batch.cancellation.GlobalDownloadManagerCancellationRecoveryPort
import moe.ouom.neriplayer.core.download.manager.batch.presentation.DownloadBatchMemberPersistence
import moe.ouom.neriplayer.core.download.manager.batch.presentation.GlobalDownloadManagerBatchPresentationPort
import moe.ouom.neriplayer.core.download.manager.batch.request.DownloadBatchRequests
import moe.ouom.neriplayer.core.download.manager.catalog.*
import moe.ouom.neriplayer.core.download.manager.catalog.DeleteRecoveryCatalog
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadProgressController
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadProgressProjection
import moe.ouom.neriplayer.core.download.manager.catalog.GlobalDownloadManagerCatalogPublicationPort
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.DOWNLOADED_SONG_BUILD_PARALLELISM
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.resolveDurableMetadataPlaybackReferenceImpl
import moe.ouom.neriplayer.core.download.manager.facade.*
import moe.ouom.neriplayer.core.download.manager.facade.isBatchWaitingOperationReadableImpl
import moe.ouom.neriplayer.core.download.manager.facade.matchesExpectedDownloadFileNameImpl
import moe.ouom.neriplayer.core.download.manager.facade.resolveBatchWaitingOperationStableKeyImpl
import moe.ouom.neriplayer.core.download.manager.facade.resolveSongLocationImpl
import moe.ouom.neriplayer.core.download.manager.facade.shouldRestartPostCoreOperationForFreshTransferImpl
import moe.ouom.neriplayer.core.download.manager.recovery.DownloadRecoveryLease
import moe.ouom.neriplayer.core.download.manager.recovery.LegacyPreviewClips
import moe.ouom.neriplayer.core.download.manager.recovery.METADATA_POST_PROCESSING_PARALLELISM
import moe.ouom.neriplayer.core.download.manager.runtime.*
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadRuntime
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.runtime.GlobalDownloadManagerSchedulingPort
import moe.ouom.neriplayer.core.download.manager.runtime.PostCoreDownloadRecoveryResult
// 使用别名，避免门面调用同名成员自身
import moe.ouom.neriplayer.core.download.manager.runtime.resolveManagedRestorableCoverReference as resolveRestorableCoverReferenceOnIo
import moe.ouom.neriplayer.core.download.manager.state.*
import moe.ouom.neriplayer.core.download.manager.state.DownloadBatchPresentationRegistry
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.manager.state.DownloadCatalogPersistenceState
import moe.ouom.neriplayer.core.download.manager.state.DownloadCatalogRefreshState
import moe.ouom.neriplayer.core.download.manager.state.DownloadClearState
import moe.ouom.neriplayer.core.download.manager.state.DownloadExecutionState
import moe.ouom.neriplayer.core.download.manager.state.DownloadNetworkPolicyState
import moe.ouom.neriplayer.core.download.manager.state.DownloadProgressCheckpointState
import moe.ouom.neriplayer.core.download.manager.state.DownloadStartupRecoveryState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedPlaybackRequestState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongDeleteState
import moe.ouom.neriplayer.core.download.manager.state.TerminalTemporaryWriteCleanupState
import moe.ouom.neriplayer.core.download.manager.wiring.GlobalDownloadManagerCatalogWiring
import moe.ouom.neriplayer.core.download.manager.wiring.GlobalDownloadManagerRuntimeWiring
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioMetadataStore
import moe.ouom.neriplayer.core.download.metadata.RestorableMetadataClearPolicy
import moe.ouom.neriplayer.core.download.policy.*
import moe.ouom.neriplayer.core.download.policy.PendingDownloadRecoverySummary
import moe.ouom.neriplayer.core.download.presentation.aggregateBatchDownloadProgress
import moe.ouom.neriplayer.core.download.presentation.hasActiveDownloadOperations
import moe.ouom.neriplayer.core.download.reconcile.ManagedLibraryReconciler
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceLookup
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.*
import moe.ouom.neriplayer.core.player.download.DownloadedSidecarReferences
import moe.ouom.neriplayer.core.player.download.network.MAX_DOWNLOAD_PARALLELISM
import moe.ouom.neriplayer.core.player.download.wiring.buildAudioDownloadCollaborators
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.BatchDownloadOverallProgress
import moe.ouom.neriplayer.data.model.download.BatchDownloadPresentationState
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadExecutionResult
import moe.ouom.neriplayer.data.model.download.DownloadFailureReason
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadTask
import moe.ouom.neriplayer.data.model.download.DownloadTaskSummary
import moe.ouom.neriplayer.data.model.download.DownloadedAudioEmbeddingState
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeleteProgress
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeleteResult
import moe.ouom.neriplayer.data.model.download.ManagedDownloadRestorableMetadata
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshOutcome
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose
import moe.ouom.neriplayer.data.model.extension.SongLabels
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.core.download/GlobalDownloadManager
 * Updated: 2026/3/24
 */


internal const val DOWNLOAD_MANAGER_TAG = "GlobalDownloadManager"

/**
 * 全局下载管理器, 统一维护下载任务和本地下载列表
 */
object GlobalDownloadManager {
    internal const val DOWNLOAD_CATALOG_CACHE_FILE_NAME = "downloaded_song_catalog_v4.json"
    internal const val METADATA_WRITE_MAX_ATTEMPTS = 3
    internal const val METADATA_WRITE_RETRY_DELAY_MS = 200L
    internal const val DOWNLOAD_TASK_PROGRESS_EMIT_INTERVAL_NS = 450_000_000L
    internal const val ASSET_ENRICHMENT_PARALLELISM = moe.ouom.neriplayer.core.player.download.network.MAX_DOWNLOAD_PARALLELISM
    internal const val ASSET_ENRICHMENT_MAX_ACTIVE_JOBS = ASSET_ENRICHMENT_PARALLELISM
    internal const val MANUAL_RETRY_TRANSFER_BOOST_TTL_NS = 5L * 60L * 1_000_000_000L
    internal const val SONG_EXECUTION_LOCK_STRIPES = 256

    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal val startupRecoveryState = DownloadStartupRecoveryState()
    internal val downloadPresentationScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default.limitedParallelism(1)
    )
    internal val downloadedSongBuildDispatcher =
        Dispatchers.IO.limitedParallelism(DOWNLOADED_SONG_BUILD_PARALLELISM)

    internal val catalogPersistence = DownloadCatalogPersistenceState<FastIndexPersistenceRequest>()

    internal val networkPolicy = DownloadNetworkPolicyState()
    val trafficRiskDownloadRequests: SharedFlow<TrafficRiskDownloadRequest> =
        networkPolicy.trafficRiskDownloadRequests

    val mobileDataDownloadInterruptionRequest:
        StateFlow<MobileDataDownloadInterruptionRequest?> =
        networkPolicy.mobileDataDownloadInterruptionRequest

    internal val progressCheckpoints = DownloadProgressCheckpointState()
    internal val latestProgressByOperation: StateFlow<
        Map<String, DownloadProgress>
        > = progressCheckpoints.latestProgressStore.snapshot

    internal val taskStore = DownloadTaskStore(
        scope = scope,
        progressEmitIntervalNs = DOWNLOAD_TASK_PROGRESS_EMIT_INTERVAL_NS
    )
    internal val downloadedSongCatalogStore = DownloadedSongCatalogStore(
        cacheFileName = DOWNLOAD_CATALOG_CACHE_FILE_NAME,
        snapshotCacheKeyProvider = ManagedDownloadStorage::currentSnapshotCacheKey,
        loggerTag = DOWNLOAD_MANAGER_TAG
    )
    internal val downloadedAudioMetadataStore = DownloadedAudioMetadataStore(
        maxWriteAttempts = METADATA_WRITE_MAX_ATTEMPTS,
        writeRetryDelayMs = METADATA_WRITE_RETRY_DELAY_MS,
        loggerTag = DOWNLOAD_MANAGER_TAG
    )
    internal val downloadedSongBuilder = DownloadedSongBuilder(
        metadataStore = downloadedAudioMetadataStore,
        loggerTag = DOWNLOAD_MANAGER_TAG
    )
    internal val managedDownloadArtifactCoordinator = ManagedDownloadArtifactCoordinator()
    internal val assetEnrichmentCoordinator = AssetEnrichmentCoordinator(
        scope = scope,
        parallelism = ASSET_ENRICHMENT_PARALLELISM,
        maxActiveJobs = ASSET_ENRICHMENT_MAX_ACTIVE_JOBS,
        timeoutMs = 120_000L
    )
    internal val managedLibraryReconciler = ManagedLibraryReconciler()
    internal val corePublicationCoordinator = DownloadCorePublicationCoordinator()
    internal val requestGenerationTracker = DownloadRequestGenerationTracker()
    internal val batchPresentations = DownloadBatchPresentationRegistry()
    private val progressProjection = DownloadProgressProjection(progressCheckpoints)
    val downloadTasks: StateFlow<List<DownloadTask>> = combine(
        taskStore.downloadTasks,
        latestProgressByOperation
    ) { tasks, latestProgress ->
        progressProjection.overlayLatestProgress(tasks, latestProgress)
    }.stateIn(
        scope = downloadPresentationScope,
        started = SharingStarted.Eagerly,
        initialValue = emptyList()
    )
    val downloadTaskSummary: StateFlow<DownloadTaskSummary> = taskStore.downloadTaskSummary
    val activeDownloadOperationsFlow: StateFlow<Boolean> = combine(
        taskStore.activeDownloadOperationsFlow,
        assetEnrichmentCoordinator.hasActiveJobs
    ) { taskOperationsActive, enrichmentActive ->
        taskOperationsActive || enrichmentActive
    }.stateIn(
        scope = downloadPresentationScope,
        started = SharingStarted.Eagerly,
        initialValue = false
    )
    val batchDownloadProgressFlow: StateFlow<BatchDownloadOverallProgress?> = combine(
        batchPresentations.presentations,
        downloadTasks
    ) { presentations: Map<Long, BatchDownloadPresentationState>, tasks: List<DownloadTask> ->
        aggregateBatchDownloadProgress(presentations.values, tasks)
    }.stateIn(
        scope = downloadPresentationScope,
        started = SharingStarted.Eagerly,
        initialValue = null
    )
    internal val downloadClear = DownloadClearState<DownloadClearSettlement>(scope)
    val isClearingDownloadTasks: StateFlow<Boolean> =
        downloadClear.visibility.isTaskProgressClearing
    val isDownloadTaskClearPresentationActive: StateFlow<Boolean> =
        combine(
            taskStore.isClearPresentationActive,
            downloadClear.visibility.isTaskProgressClearing
        ) { presentationActive, taskProgressClearing ->
            presentationActive && taskProgressClearing
        }.stateIn(
            scope = downloadPresentationScope,
            started = SharingStarted.Eagerly,
            initialValue = false
        )
    val isDownloadTaskClearPresentationCleared: StateFlow<Boolean> =
        combine(
            downloadClear.visibility.isTaskPresentationCleared,
            downloadClear.visibility.isTaskProgressClearing
        ) { presentationCleared, taskProgressClearing ->
            presentationCleared && taskProgressClearing
        }.stateIn(
            scope = downloadPresentationScope,
            started = SharingStarted.Eagerly,
            initialValue = false
        )
    val downloadClearProgress: StateFlow<DownloadClearVisibility.ClearProgress?> =
        downloadClear.visibility.progress

    internal val downloadedSongCatalog = DownloadedSongCatalogState()
    val downloadedSongs: StateFlow<List<DownloadedSong>> = downloadedSongCatalog.songs
    /** 旧版保存的试听片段：音频引用到文件大小，大小不一致说明已重新下载 */
    val legacyPreviewClips: StateFlow<Map<String, Long>> = downloadedSongCatalog.legacyPreviewClips
    val downloadPresenceVersion: StateFlow<Int> = downloadedSongCatalog.presenceVersion

    internal val catalogRefresh = DownloadCatalogRefreshState()
    val isRefreshing: StateFlow<Boolean> = catalogRefresh.isRefreshing

    internal val downloadCancellation = DownloadCancellationState()
    internal val terminalTemporaryWriteCleanup = TerminalTemporaryWriteCleanupState()
    internal val downloadedSongDeletes = DownloadedSongDeleteState()
    val downloadedSongDeleteProgress: StateFlow<DownloadedSongDeleteProgress?> =
        downloadedSongDeletes.progress
    val downloadedSongDeleteFailureDismissed: StateFlow<Boolean> =
        downloadedSongDeletes.failureDismissed

    fun dismissDownloadedSongDeleteFailure(context: Context, deleteId: Long) =
        runtimeWiring.downloadMigrationRecovery.dismissDownloadedSongDeleteFailure(context, deleteId)

    internal fun restoreDownloadedSongDeleteFailureDismissal(context: Context) =
        runtimeWiring.downloadStartup.restoreDownloadedSongDeleteFailureDismissal(context)

    internal fun resetDownloadedSongDeleteFailureDismissal(context: Context) =
        runtimeWiring.downloadMigrationRecovery.resetDownloadedSongDeleteFailureDismissal(context)

    internal val downloadedPlayback = DownloadedPlaybackRequestState()

    internal val executionState = DownloadExecutionState(
        songExecutionLockStripes = SONG_EXECUTION_LOCK_STRIPES,
        metadataPostProcessingParallelism = METADATA_POST_PROCESSING_PARALLELISM,
        manualRetryBoostTtlNs = MANUAL_RETRY_TRANSFER_BOOST_TTL_NS
    )

    internal fun requestManualRetryTransferBoost(request: DownloadExecutionRequest) =
        runtimeWiring.downloadTransferAdmission.requestManualRetryTransferBoost(request)

    internal fun consumeManualRetryTransferBoost(operationId: String): Boolean =
        executionState.consumeManualRetryTransferBoost(operationId)
    internal val downloadAdmissionGate = DownloadAdmissionGate()

    internal val admission = DownloadAdmission(
        scope = scope,
        downloadAdmissionGate = downloadAdmissionGate,
        startupRecoveryState = startupRecoveryState,
        networkPolicy = networkPolicy,
        downloadCancellation = downloadCancellation,
        downloadedSongDeletes = downloadedSongDeletes,
        port = GlobalDownloadManagerAdmissionPort
    )

    private val batchMemberPersistence = DownloadBatchMemberPersistence(
        scope = scope,
        batchPresentations = batchPresentations
    )

    internal val batchPresentation = DownloadBatchPresentation(
        scope = scope,
        batchPresentations = batchPresentations,
        taskStore = taskStore,
        downloadCancellation = downloadCancellation,
        downloadedSongCatalog = downloadedSongCatalog,
        managedDownloadArtifactCoordinator = managedDownloadArtifactCoordinator,
        members = batchMemberPersistence,
        applicationContext = { DownloadHosts.environment.applicationContext },
        currentNetworkGeneration = { audio.networkRecovery.currentDownloadNetworkGeneration() },
        port = GlobalDownloadManagerBatchPresentationPort
    )

    internal val batchRequests = DownloadBatchRequests(
        scope = scope,
        admission = admission,
        taskStore = taskStore,
        requestGenerationTracker = requestGenerationTracker
    )

    internal val cancellationRecovery = DownloadCancellationRecovery(
        scope = scope,
        downloadCancellation = downloadCancellation,
        requestGenerationTracker = requestGenerationTracker,
        applicationContext = { DownloadHosts.environment.applicationContext },
        port = GlobalDownloadManagerCancellationRecoveryPort
    )

    internal val catalogPublication = DownloadCatalogPublication(
        scope = scope,
        downloadedSongCatalog = downloadedSongCatalog,
        downloadedSongDeletes = downloadedSongDeletes,
        catalogPersistence = catalogPersistence,
        downloadedSongCatalogStore = downloadedSongCatalogStore,
        port = GlobalDownloadManagerCatalogPublicationPort
    )

    private val batchMemberSettlement = DownloadBatchMemberSettlement(batchPresentations, taskStore, batchPresentation)

    internal val progressController = DownloadProgressController(
        scope = scope,
        taskStore = taskStore,
        progressCheckpoints = progressCheckpoints,
        admission = admission,
        batchPresentation = batchPresentation,
        members = batchMemberPersistence,
        applicationContext = { DownloadHosts.environment.applicationContext },
        audioProgress = { audio.progressStore },
        stallSettlementPort = batchMemberSettlement
    )

    internal val scheduling = DownloadScheduling(
        scope = scope,
        startupRecoveryState = startupRecoveryState,
        downloadAdmissionGate = downloadAdmissionGate,
        admission = admission,
        port = GlobalDownloadManagerSchedulingPort
    )

    private val optimisticCatalogEntry = DownloadOptimisticCatalogEntry(downloadedSongCatalog)

    internal val downloadRuntime = DownloadRuntime(
        scope = scope,
        executionState = executionState,
        downloadCancellation = downloadCancellation,
        downloadedSongCatalog = downloadedSongCatalog,
        catalogPublication = catalogPublication,
        audioOperations = { audio.operationRegistry },
        assetEnrichmentCoordinator = assetEnrichmentCoordinator,
        optimisticCatalogEntry = optimisticCatalogEntry
    )

    internal val clearProgress = DownloadClearProgress(
        downloadClear = downloadClear,
        applicationContext = { DownloadHosts.environment.applicationContext }
    )

    internal val legacyPreviewClipRecovery = LegacyPreviewClips(
        scope = scope,
        downloadAdmissionGate = downloadAdmissionGate,
        startupRecoveryState = startupRecoveryState,
        downloadedSongCatalog = downloadedSongCatalog,
        admission = admission
    )

    internal val networkPolicyPause = DownloadNetworkPolicyPause(
        networkPolicy = networkPolicy,
        taskStore = taskStore,
        admission = admission,
        scheduling = scheduling,
        audioOperations = { audio.operationRegistry },
        currentNetworkGeneration = { audio.networkRecovery.currentDownloadNetworkGeneration() },
        pauseAudioDownloads = { audio.cancellation.pauseDownloadsForNetworkPolicy(it) }
    )

    internal val recoveryLease = DownloadRecoveryLease(
        managedDownloadArtifactCoordinator = managedDownloadArtifactCoordinator
    )

    internal val deleteRecoveryCatalog = DeleteRecoveryCatalog(
        downloadedSongCatalog = downloadedSongCatalog,
        catalogPublication = catalogPublication
    )

    private val audio = buildAudioDownloadCollaborators()
    private val runtimeDependencies = DownloadRuntimeDependencies(audio, optimisticCatalogEntry)
    private val catalogWiring = GlobalDownloadManagerCatalogWiring(audio, runtimeDependencies)
    internal val catalogPlayback = catalogWiring.catalogPlayback
    internal val catalogScan = catalogWiring.catalogScan
    private val catalogMetadata = catalogWiring.catalogMetadata
    internal val catalogArtifacts = catalogWiring.catalogArtifacts
    internal val corePublicationRecovery = catalogWiring.corePublicationRecovery
    internal val commitArtifacts = catalogWiring.commitArtifacts
    internal val clearArtifacts = catalogWiring.clearArtifacts
    internal val finalizedPublication = catalogWiring.finalizedPublication
    internal val clearCoordinator = catalogWiring.clearCoordinator
    internal val enrichment = catalogWiring.enrichment
    internal val clearFence = catalogWiring.clearFence
    internal val coreCommit = catalogWiring.coreCommit
    internal val clearRecovery = catalogWiring.clearRecovery
    internal val finalization = catalogWiring.finalization
    internal val catalogDeletion = catalogWiring.catalogDeletion
    internal val deleteWaitingTasks = catalogWiring.deleteWaitingTasks
    internal val catalogDeleteFiles = catalogWiring.catalogDeleteFiles
    private val runtimeWiring = GlobalDownloadManagerRuntimeWiring(
        audio, runtimeDependencies, catalogWiring.existingAudio, catalogWiring.taskCancellation
    )

    internal fun onWifiBoundDownloadNetworkRestored(
        context: Context,
        reason: String,
        networkGeneration: Long = audio.networkRecovery.currentDownloadNetworkGeneration()
    ): Boolean =
        runtimeWiring.downloadRecoveryTriggers.onWifiBoundDownloadNetworkRestoredImpl(context, reason, networkGeneration)

    /** 本批次刚写入的 request 尚未重新从 Room 解码时，仍可安全参与提升 */
    internal fun resolveBatchWaitingOperationStableKey(
        directRequest: DownloadExecutionRequest?,
        metadataStableKey: String?,
        identityStableKey: String?
    ): String? =
        resolveBatchWaitingOperationStableKeyImpl(directRequest, metadataStableKey, identityStableKey)

    internal fun isBatchWaitingOperationReadable(
        directRequest: DownloadExecutionRequest?,
        metadataAvailable: Boolean,
        stableKey: String?,
        identityStableKey: String?
    ): Boolean =
        isBatchWaitingOperationReadableImpl(directRequest, metadataAvailable, stableKey, identityStableKey)

    internal fun launchDownloadRecovery(block: suspend CoroutineScope.() -> Unit): Job = scope.launch(block = block)

    internal suspend fun awaitStartupDownloadProgressRestore() = startupRecoveryState.awaitStartupProgressRestore()

    internal fun openDownloadRecoveryTicket(): Long? = downloadAdmissionGate.openTicketOrNull()

    internal fun isDownloadRecoveryTicketCurrent(context: Context, ticket: Long): Boolean =
        admission.isDownloadAdmissionTicketCurrent(context, ticket)

    /** 存储空间恢复 worker 使用同一套栅栏提升等待意图，避免绕过迁移和清空保护 */
    internal suspend fun promoteWaitingStorageMutationsForDownloadPump(context: Context): Int {
        return admission.promoteWaitingStorageMutationsForRecovery(context.applicationContext)
    }

    internal fun recoverPendingDownloadsAfterStorageMutation(context: Context) =
        runtimeWiring.downloadRecoveryTriggers.recoverPendingDownloadsAfterStorageMutationImpl(context)

    /** 串行处理所有持久恢复触发请求，调用方会挂起直到当前恢复释放槽位 */
    internal suspend inline fun <T> withPendingDownloadRecoverySlot(
        reason: String,
        crossinline block: suspend () -> T
    ): T =
        startupRecoveryState.withPendingDownloadRecoverySlot(reason, block)

    /** legacy 队列导入完成后立即触发泵，避免等下一次网络回调才恢复 */
    fun wakeDownloadExecutionPumpAfterLegacyQueueBootstrap(context: Context) {
        scheduling.wakeDownloadExecutionPump(
            context = context,
            reason = "legacy_queue_bootstrap"
        )
    }

    /** Core 音频已 durable 后立即补位，资产增强仍由独立队列异步处理 */
    internal fun wakeDownloadExecutionPumpAfterCoreCommit(
        context: Context,
        operationId: String? = null,
        attemptId: Long? = null,
        transferOwnerToken: Long? = null
    ): Boolean =
        runtimeWiring.downloadRecoveryTriggers.wakeDownloadExecutionPumpAfterCoreCommitImpl(context, operationId, attemptId, transferOwnerToken)

    /** transfer owner 争抢失败后立即让共享泵重新扫描，而不是等待退避窗口 */
    internal fun wakeDownloadExecutionPumpAfterTransferAdmissionDeferred(context: Context) =
        runtimeWiring.downloadRecoveryTriggers.wakeDownloadExecutionPumpAfterTransferAdmissionDeferredImpl(context)

    /** 并行数提高后立即让共享水泵补足空出的 transfer lane */
    internal fun wakeDownloadExecutionPumpAfterParallelismChanged(context: Context) =
        runtimeWiring.downloadRecoveryTriggers.wakeDownloadExecutionPumpAfterParallelismChangedImpl(context)

    fun initialize(context: Context) =
        runtimeWiring.downloadStartup.initializeImpl(context)

    internal suspend fun recoverPostCoreDownloadsForWorker(
        context: Context,
        expectedAdmissionTicket: Long? = null
    ): PostCoreDownloadRecoveryResult =
        runtimeWiring.downloadPostCoreRecovery.recoverPostCoreDownloadsForWorkerImpl(context, expectedAdmissionTicket)

    suspend fun reconcileMaterializedLegacyDownloads(context: Context): ManagedLibraryRefreshOutcome =
        runtimeWiring.downloadMigrationRecovery.reconcileMaterializedLegacyDownloadsImpl(context)

    /**
     * 迁移前发现 pending 时只收敛下载提交凭据，避免 durable 迁移请求把通用恢复挡住
     *
     * 恢复函数自行取得独占目录租约，无法读取或无法证明归属的文件继续保留
     */
    internal suspend fun reconcilePendingDownloadsAfterMigrationBlocked(
        context: Context,
        sourceDirectoryUri: String? = null
    ) =
        runtimeWiring.downloadMigrationRecovery.reconcilePendingDownloadsAfterMigrationBlockedImpl(context, sourceDirectoryUri)

    /**
     * 在迁移状态占位前收敛 pending 音频，避免恢复路径被自己的状态机挡住
     *
     * WaitingForRetry 仍然保留，迁移 Worker 随后可以复用同一个 operation
     */
    internal suspend fun reconcilePendingDownloadsBeforeMigrationDetailed(
        context: Context,
        sourceDirectoryUri: String? = null,
        directoryMutationLeaseOwned: Boolean = false
    ): PendingDownloadRecoverySummary =
        runtimeWiring.downloadMigrationRecovery.reconcilePendingDownloadsBeforeMigrationDetailedImpl(context, sourceDirectoryUri, directoryMutationLeaseOwned)

    fun recoverPendingDownloadsForNetworkRestored(context: Context, reason: String) =
        runtimeWiring.downloadRecoveryTriggers.recoverPendingDownloadsForNetworkRestoredImpl(context, reason)

    /**
     * WIFI 刚恢复时 provider 和 Connectivity callback 可能仍在收敛，
     * 用短窗口串行探测，避免一次过早回调把恢复机会丢掉。
     */
    internal fun scheduleWifiRecoveryProbe(context: Context, reason: String) =
        runtimeWiring.downloadRecoveryTriggers.scheduleWifiRecoveryProbeImpl(context, reason)

    fun hasPendingRecoveryCandidates(context: Context): Boolean =
        runtimeDependencies.downloadRecoveryCandidates.hasPendingRecoveryCandidatesImpl(context)

    fun requestPendingDownloadRecoveryDecisionIfNeeded(
        context: Context,
        reason: String
    ) =
        runtimeWiring.downloadRecoveryTriggers.requestPendingDownloadRecoveryDecisionIfNeededImpl(context, reason)

    fun hasActiveDownloadOperations(): Boolean {
        return taskStore.hasActiveDownloadOperations() ||
            assetEnrichmentCoordinator.hasActiveJobs.value
    }

    internal fun buildDownloadedSongCatalogIndex(
        songs: List<DownloadedSong>
    ): DownloadedSongCatalogIndex {
        return moe.ouom.neriplayer.core.download.catalog.buildDownloadedSongCatalogIndex(songs)
    }

    fun scanLocalFiles(context: Context, forceRefresh: Boolean = false) =
        catalogScan.scanLocalFiles(context, forceRefresh)

    /**
     * 请求一次最终扫描并等待列表发布完成，迁移等需要强一致结果的流程使用此接口
     */
    suspend fun scanLocalFilesAwait(
        context: Context,
        forceRefresh: Boolean = false
    ): ManagedLibraryRefreshOutcome =
        catalogScan.scanLocalFilesAwaitImpl(context, forceRefresh)

    fun refreshDownloadDirectory(
        context: Context,
        operationId: String,
        onResult: suspend (ManagedLibraryRefreshOutcome) -> Unit
    ): Deferred<Unit> =
        catalogScan.refreshDownloadDirectoryImpl(context, operationId, onResult)

    internal fun shouldCompleteProcessingAfterCatalogPublish(
        state: ManagedLibraryProcessingState,
        migrationRequestActive: Boolean
    ): Boolean =
        catalogScan.shouldCompleteProcessingAfterCatalogPublishImpl(state, migrationRequestActive)

    fun refreshDownloadedSongsForManager(
        context: Context,
        forceRefresh: Boolean = false
    ) {
        val appContext = context.applicationContext
        catalogScan.scanLocalFiles(appContext, forceRefresh = forceRefresh)
    }

    /** 当前快照的音频引用优先于旧 metadata，避免迁移后恢复 app-private URI */
    internal fun resolveDurableMetadataPlaybackReference(
        audio: StoredEntry,
        metadata: DownloadedAudioMetadata?
    ): String? =
        resolveDurableMetadataPlaybackReferenceImpl(audio, metadata)

    fun syncDownloadedSongMetadata(
        song: SongItem,
        clearRestorableOverrides: RestorableMetadataClearPolicy =
            RestorableMetadataClearPolicy()
    ) =
        catalogMetadata.syncDownloadedSongMetadataImpl(SongLabels.original(song), clearRestorableOverrides)

    /**
     * 从 Managed root 读取恢复基线，避免把当前 Room 或 filesDir 状态当作权威
     */
    suspend fun readManagedRestorableMetadata(
        context: Context,
        song: SongItem
    ): ManagedDownloadRestorableMetadata? =
        runtimeWiring.downloadExistingAudio.readManagedRestorableMetadata(context, song)

    suspend fun resolveManagedRestorableCoverReference(
        context: Context,
        metadata: ManagedDownloadRestorableMetadata,
        baseline: Boolean
    ): String? =
        resolveRestorableCoverReferenceOnIo(context, metadata, baseline)

    suspend fun syncDownloadedSongMetadataNow(
        song: SongItem,
        clearRestorableOverrides: RestorableMetadataClearPolicy =
            RestorableMetadataClearPolicy()
    ): DownloadedSongMetadataSyncOutcome =
        catalogMetadata.syncDownloadedSongMetadataNowImpl(SongLabels.original(song), clearRestorableOverrides)

    internal suspend fun buildDownloadedSong(
        context: Context,
        storedAudio: StoredEntry,
        snapshot: DownloadLibrarySnapshot? = null,
        existingDownloadTime: Long? = null,
        loadLyricContents: Boolean = false,
        resolveLyricFallbacks: Boolean = false,
        allowSlowLocalInspection: Boolean = true,
        verifySnapshotReferences: Boolean = true
    ): DownloadedSong = downloadedSongBuilder.build(
        context = context,
        storedAudio = storedAudio,
        snapshot = snapshot,
        existingDownloadTime = existingDownloadTime,
        loadLyricContents = loadLyricContents,
        resolveLyricFallbacks = resolveLyricFallbacks,
        allowSlowLocalInspection = allowSlowLocalInspection,
        verifySnapshotReferences = verifySnapshotReferences
    )

    internal suspend fun persistDownloadedMetadata(
        context: Context,
        audio: StoredEntry,
        song: SongItem,
        sidecarReferences: DownloadedSidecarReferences? = null,
        downloadFinalized: Boolean = true,
        metadataEmbeddingState: DownloadedAudioEmbeddingState? = null,
        resolveExistingSidecars: Boolean = true,
        artifactStateOverride: String? = null,
        operationId: String? = null,
        clearRestorableOverrides: RestorableMetadataClearPolicy =
            RestorableMetadataClearPolicy(),
        existingMetadataHint: DownloadedAudioMetadata? = null
    ): Boolean = downloadedAudioMetadataStore.persist(
        context = context,
        audio = audio,
        song = song,
        sidecarReferences = sidecarReferences,
        downloadFinalized = downloadFinalized,
        metadataEmbeddingState = metadataEmbeddingState,
        resolveExistingSidecars = resolveExistingSidecars,
        artifactStateOverride = artifactStateOverride,
        operationId = operationId,
        clearRestorableOverrides = clearRestorableOverrides,
        existingMetadataHint = existingMetadataHint
    )

    internal suspend fun readDownloadedMetadata(
        context: Context,
        audio: StoredEntry,
        metadataEntry: StoredEntry? = null
    ): DownloadedAudioMetadata? = downloadedAudioMetadataStore.read(
        context = context,
        audio = audio,
        metadataEntry = metadataEntry
    )

    internal fun trustedManagedMetadataReference(
        reference: String?,
        snapshot: DownloadLibrarySnapshot
    ): String? {
        return ManagedDownloadArtifactPlanner.trustedMetadataReference(reference, snapshot)
    }

    internal suspend fun rollbackCancelledDownload(
        context: Context,
        song: SongItem,
        storedAudio: StoredEntry?,
        sidecarReferences: DownloadedSidecarReferences? = null,
        operationId: String? = null
    ) =
        runtimeWiring.downloadExistingAudio.rollbackCancelledDownload(context, song, storedAudio, sidecarReferences, operationId)

    suspend fun deleteDownloadedSongsWithResult(
        context: Context,
        songs: List<DownloadedSong>,
        deleteEntireLibrary: Boolean = false
    ): DownloadedSongDeleteResult =
        catalogDeletion.deleteDownloadedSongsWithResultImpl(context, songs, deleteEntireLibrary)

    fun playDownloadedSong(context: Context, song: DownloadedSong) =
        catalogPlayback.playDownloadedSongImpl(context, song)

    fun hasDownloadedSongCached(song: SongItem): Boolean {
        return findDownloadedSongCached(song) != null
    }

    fun findDownloadedSongCached(song: SongItem): DownloadedSong? {
        return downloadedSongCatalog.index.find(song)
    }

    val downloadedSongCatalogReady: StateFlow<Boolean> get() = downloadedSongCatalog.readiness
    fun isDownloadedSongCatalogReady(): Boolean = downloadedSongCatalog.ready

    fun findAccessibleDownloadedSongPlaybackUri(context: Context, song: SongItem): String? =
        catalogPlayback.findAccessibleDownloadedSongPlaybackUriImpl(context, song)

    fun findFastCachedDownloadedSongPlaybackUri(context: Context, song: SongItem): String? =
        catalogPlayback.findFastCachedDownloadedSongPlaybackUriImpl(context, song)

    fun startDownload(context: Context, song: SongItem) = startAllowedByMods(scope, listOf(song), downloadAdmissionGate::ticket) { allowed ->
        runtimeWiring.downloadUserRequests.scheduleUserDownload(context, allowed.single(), skipTrafficRiskPrompt = false)
    }

    suspend fun startDownload(
        context: Context,
        song: SongItem,
        operationId: String,
        preserveStaging: Boolean = false,
        preparedAttemptId: Long? = null
    ): DownloadExecutionResult =
        runtimeWiring.downloadExecution.startDownloadImpl(context, song, operationId, preserveStaging, preparedAttemptId)

    internal suspend fun executeDownloadOperation(
        context: Context,
        song: SongItem,
        operationId: String,
        preserveStaging: Boolean = false,
        preparedAttemptId: Long? = null,
        admissionTicket: Long? = null
    ): DownloadExecutionResult =
        runtimeWiring.downloadExecution.executeDownloadOperationImpl(context, song, operationId, preserveStaging, preparedAttemptId, admissionTicket)

    internal fun shouldRestartPostCoreOperationForFreshTransfer(
        operationState: String?,
        artifactClaim: ManagedDownloadArtifactClaim
    ): Boolean =
        shouldRestartPostCoreOperationForFreshTransferImpl(operationState, artifactClaim)

    internal fun stopDownloadOperation(
        context: Context,
        songKey: String,
        expectedAttemptId: Long?,
        rememberForRetry: Boolean,
        operationId: String? = null,
        knownOperationState: String? = null
    ) =
        runtimeWiring.downloadExecution.stopDownloadOperationImpl(context, songKey, expectedAttemptId, rememberForRetry, operationId, knownOperationState)

    internal fun cancelDownloadOperationFromHost(
        songKey: String,
        operationId: String? = null
    ) =
        runtimeWiring.downloadExecution.cancelDownloadOperationFromHostImpl(songKey, operationId)

    fun startBatchDownload(context: Context, songs: List<SongItem>, wifiOnly: Boolean = false) =
        startAllowedByMods(scope, songs, downloadAdmissionGate::ticket) { allowed ->
            runtimeWiring.downloadBatchStartup.startBatchDownload(context, allowed, skipTrafficRiskPrompt = wifiOnly, deferForNetworkPolicy = wifiOnly, wifiOnly = wifiOnly)
        }

    fun confirmTrafficRiskDownload(
        context: Context,
        request: TrafficRiskDownloadRequest
    ) =
        runtimeWiring.downloadUserRequests.confirmTrafficRiskDownloadImpl(context, request)

    fun updateTaskStatus(
        songKey: String,
        status: DownloadStatus,
        expectedAttemptId: Long? = null,
        settleBatchPresentation: Boolean = true,
        operationId: String? = null,
        failureReason: DownloadFailureReason? = null
    ) = runtimeDependencies.downloadTaskPresentationUpdates.updateTaskStatusImpl(
        songKey,
        status,
        expectedAttemptId,
        settleBatchPresentation,
        operationId,
        failureReason
    )

    fun removeDownloadTask(songKey: String, expectedAttemptId: Long? = null) {
        taskStore.removeDownloadTask(
            songKey = songKey,
            expectedAttemptId = expectedAttemptId
        )
    }

    internal fun clearBatchDownloadPresentation(batchId: Long? = null) =
        batchPresentations.clearBatchDownloadPresentation(batchId)

    internal fun invalidateDownloadRequestGenerations(songKeys: Collection<String>) =
        catalogWiring.taskCancellation.invalidateDownloadRequestGenerations(songKeys)

    fun clearSongCancelled(songKey: String) {
        downloadCancellation.unmarkCancelled(songKey)
    }

    fun cancelDownloadTask(songKey: String) {
        catalogWiring.taskCancellation.requestDownloadTaskCancellation(setOf(songKey))
    }

    fun clearFailedDownloadTasks() =
        catalogWiring.taskCancellation.clearFailedDownloadTasks()

    fun clearAllDownloadTasks() = cancelAllDownloadTasks()

    fun cancelAllDownloadTasks() {
        runtimeWiring.downloadTaskClear.requestAllDownloadTaskCancellation()
    }

    fun interruptDownloadsForWifiDisconnected(
        callbackNetworkType: TrafficNetworkType?,
        networkGeneration: Long? = null
    ) =
        runtimeWiring.downloadInteraction.interruptDownloadsForWifiDisconnectedImpl(callbackNetworkType, networkGeneration)

    fun continueDownloadsOnMobileData(
        context: Context,
        request: MobileDataDownloadInterruptionRequest
    ) =
        runtimeWiring.downloadInteraction.continueDownloadsOnMobileDataImpl(context, request)

    fun waitDownloadsForWifi(request: MobileDataDownloadInterruptionRequest) =
        runtimeWiring.downloadInteraction.waitDownloadsForWifiImpl(request)

    fun cancelAllDownloadsForMobileData(request: MobileDataDownloadInterruptionRequest) {
        if (networkPolicy.currentInterruptionRequest?.id != request.id) {
            return
        }
        networkPolicy.dismissInterruptionRequest()
        cancelAllDownloadTasks()
    }

    internal suspend fun recoverPendingDownloadsFromWifiWake(
        context: Context,
        admissionTicket: Long? = downloadAdmissionGate.openTicketOrNull()
    ): Boolean =
        runtimeWiring.downloadInteraction.recoverPendingDownloadsFromWifiWakeImpl(context, admissionTicket)

    fun isSongCancelled(songKey: String): Boolean {
        return downloadCancellation.isCancelled(songKey)
    }

    internal fun isDownloadAttemptCurrent(songKey: String, attemptId: Long?): Boolean {
        return taskStore.isDownloadAttemptCurrent(songKey, attemptId)
    }

    internal suspend fun <T> withSongExecutionLock(
        songKey: String,
        block: suspend () -> T
    ): T =
        downloadRuntime.withSongExecutionLock(songKey, block)

    internal fun isDownloadAttemptActive(
        songKey: String,
        expectedAttemptId: Long? = null
    ): Boolean =
        taskStore.isDownloadAttemptActive(songKey, expectedAttemptId)

    fun resumeDownloadTask(context: Context, songKey: String) =
        runtimeWiring.downloadTaskInteraction.resumeDownloadTaskImpl(context, songKey)

    internal fun buildOptimisticDownloadedSong(
        song: SongItem,
        storedAudio: StoredEntry,
        sidecarReferences: DownloadedSidecarReferences? = null
    ): DownloadedSong =
        runtimeDependencies.downloadOptimisticCatalogEntry.buildOptimisticDownloadedSongImpl(song, storedAudio, sidecarReferences)

    internal fun resolveSongLocation(song: SongItem): String? =
        resolveSongLocationImpl(song)

    internal fun inspectDownloadedAudioDetails(
        context: Context,
        storedAudio: StoredEntry
    ) = downloadedSongBuilder.inspectAudioDetails(context, storedAudio)

    internal fun matchesExpectedDownloadFileName(
        song: SongItem,
        audio: StoredEntry
    ): Boolean =
        matchesExpectedDownloadFileNameImpl(song, audio)

    internal suspend fun cleanupUnfinalizedDownloadForRetry(
        context: Context,
        song: SongItem,
        forceStorageRefresh: Boolean
    ) =
        runtimeWiring.downloadExistingAudio.cleanupUnfinalizedDownloadForRetry(context, song, forceStorageRefresh)

    internal suspend fun continueDownloadsOnMobileDataAndWake(
        context: Context,
        request: MobileDataDownloadInterruptionRequest,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Boolean =
        runtimeWiring.downloadInteraction.continueDownloadsOnMobileDataAndWake(context, request, database)

    internal suspend fun deferQueuedDownloadStartForNetworkPolicyIfNeeded(
        context: Context,
        songs: List<SongItem>,
        attemptIdsBySongKey: Map<String, Long>,
        requestGeneration: Long,
        reason: String,
        deferForNetworkPolicy: Boolean
    ): Set<String> =
        runtimeWiring.downloadNetworkPolicy.deferQueuedDownloadStartForNetworkPolicyIfNeeded(
            context,
            songs,
            attemptIdsBySongKey,
            requestGeneration,
            reason,
            deferForNetworkPolicy
        )

    internal fun findFastCachedDownloadedSong(
        context: Context,
        song: SongItem,
        catalogIndex: DownloadedSongCatalogIndex = downloadedSongCatalog.index,
        observeReference: (String) -> ManagedDownloadReferenceLookup.Observation? = { reference ->
            ManagedDownloadReferenceLookup.inspectWithSize(context, reference)
        }
    ): DownloadedSong? =
        runtimeWiring.downloadExistingAudio.findFastCachedDownloadedSong(context, song, catalogIndex, observeReference)

    internal suspend fun invalidCoreAudioReason(
        context: Context,
        song: SongItem,
        audio: StoredEntry,
        operationId: String
    ): String? =
        runtimeDependencies.downloadInvalidCoreRecovery.invalidCoreAudioReason(context, song, audio, operationId)

    internal fun publishDownloadStage(
        song: SongItem,
        stage: DownloadStage,
        operationId: String? = null,
        attemptId: Long? = null,
        bytesRead: Long = 0L,
        totalBytes: Long = 0L
    ) =
        runtimeDependencies.downloadTaskPresentationUpdates.publishDownloadStage(song, stage, operationId, attemptId, bytesRead, totalBytes)

    internal suspend fun reclaimOrphanedTransferLeaseIfSafe(
        context: Context,
        song: SongItem,
        operationId: String?,
        leaseOwnerId: String?,
        artifactClaim: ManagedDownloadArtifactClaim?,
        userInitiated: Boolean
    ): ManagedDownloadArtifactClaim? =
        runtimeWiring.downloadTransferAdmission.reclaimOrphanedTransferLeaseIfSafe(context, song, operationId, leaseOwnerId, artifactClaim, userInitiated)

    internal suspend fun recoverPendingAudioWritesFromRoot(
        context: Context,
        directoryMutationLeaseOwned: Boolean = false,
        directoryUri: String? = null,
        admissionTicket: Long? = downloadAdmissionGate.openTicketOrNull()
    ): PendingDownloadRecoverySummary =
        runtimeWiring.downloadArtifactRecovery.recoverPendingAudioWritesFromRoot(context, directoryMutationLeaseOwned, directoryUri, admissionTicket)

    internal suspend fun recoverPostCoreDownloadOperation(
        context: Context,
        song: SongItem,
        operationId: String,
        expectedAttemptId: Long?,
        admissionTicket: Long,
        expeditedAssetEnrichment: Boolean = false
    ): Boolean =
        runtimeWiring.downloadPostCoreOperationRecovery.recoverPostCoreDownloadOperation(
            context,
            song,
            operationId,
            expectedAttemptId,
            admissionTicket,
            expeditedAssetEnrichment
        )

    internal suspend fun recoverUnfinalizedPublishedAudioFromRoot(
        context: Context,
        admissionTicket: Long? = downloadAdmissionGate.openTicketOrNull()
    ) =
        runtimeWiring.downloadArtifactRecovery.recoverUnfinalizedPublishedAudioFromRoot(context, admissionTicket)

    internal fun requestAllDownloadTaskCancellation(
        purpose: DownloadClearPurpose = DownloadClearPurpose.TASK_PROGRESS,
        forceConvergence: Boolean = false
    ): Job =
        runtimeWiring.downloadTaskClear.requestAllDownloadTaskCancellation(purpose, forceConvergence)

    internal fun requestDownloadTaskCancellation(songKeys: Collection<String>): Job? =
        catalogWiring.taskCancellation.requestDownloadTaskCancellation(songKeys)

    internal suspend fun requeueInvalidCoreAudio(
        context: Context,
        song: SongItem,
        operationId: String,
        audioReference: String?,
        expectedLeaseId: String?,
        reason: String,
        directoryLeaseOwned: Boolean = false
    ): Boolean =
        runtimeDependencies.downloadInvalidCoreRecovery.requeueInvalidCoreAudio(context, song, operationId, audioReference, expectedLeaseId, reason, directoryLeaseOwned)

    internal suspend fun resolveCoreRecoveryAudioCandidate(
        context: Context,
        song: SongItem,
        operationId: String?,
        forceRefreshSnapshot: Boolean = false,
        allowFormalAudio: Boolean = false,
        preferredAudioName: String? = null
    ): CoreRecoveryAudioCandidate? =
        runtimeDependencies.downloadCoreAudioLookup.resolveCoreRecoveryAudioCandidate(context, song, operationId, forceRefreshSnapshot, allowFormalAudio, preferredAudioName)

    internal fun scheduleCancellationConvergence(
        context: Context,
        songKey: String,
        cancellationGeneration: Long?,
        operationIds: Set<String> = emptySet()
    ) =
        catalogWiring.taskCancellation.scheduleCancellationConvergence(context, songKey, cancellationGeneration, operationIds)

    internal fun startBatchDownload(
        context: Context,
        songs: List<SongItem>,
        skipTrafficRiskPrompt: Boolean,
        cleanupBeforeStart: Boolean = true,
        deferForNetworkPolicy: Boolean = false,
        userInitiated: Boolean = true,
        requestedAdmissionTicket: Long? = null,
        awaitAdmissionWhenUnavailable: Boolean = true
    ): Job? =
        runtimeWiring.downloadBatchStartup.startBatchDownload(
            context,
            songs,
            skipTrafficRiskPrompt,
            cleanupBeforeStart,
            deferForNetworkPolicy,
            userInitiated,
            requestedAdmissionTicket,
            awaitAdmissionWhenUnavailable
        )

    internal suspend fun validateExistingDownloadedAudio(
        context: Context,
        song: SongItem,
        audio: StoredEntry,
        snapshotMetadata: DownloadedAudioMetadata? = null
    ): StoredEntry? =
        runtimeWiring.downloadExistingAudio.validateExistingDownloadedAudio(context, song, audio, snapshotMetadata)
}
