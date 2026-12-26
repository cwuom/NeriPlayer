package moe.ouom.neriplayer.core.download.manager.recovery

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.CancelledPendingDownloadOperation
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadLibrarySnapshot
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.StartupRecoveryResult
import moe.ouom.neriplayer.core.download.StoredEntry
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.artifact.*
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactPublicationLease
import moe.ouom.neriplayer.core.download.artifact.finalizedPublicationLeaseOrNull
import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadArtifactPlanner
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.persistence.CoreCommitJournalRecovery
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.manager.admission.*
import moe.ouom.neriplayer.core.download.manager.batch.*
import moe.ouom.neriplayer.core.download.manager.catalog.*
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.buildSongFromDurableMetadata
import moe.ouom.neriplayer.core.download.manager.commit.DownloadFinalization
import moe.ouom.neriplayer.core.download.manager.commit.DownloadFinalizedPublication
import moe.ouom.neriplayer.core.download.manager.facade.*
import moe.ouom.neriplayer.core.download.manager.runtime.*
import moe.ouom.neriplayer.core.download.manager.state.*
import moe.ouom.neriplayer.core.download.metadata.DownloadedAudioMetadataStore
import moe.ouom.neriplayer.core.download.policy.*
import moe.ouom.neriplayer.core.download.policy.PendingDownloadRecoverySummary
import moe.ouom.neriplayer.core.download.policy.commit.finalizedPublicationRecoveryLeaseOwnerId
import moe.ouom.neriplayer.core.download.policy.commit.requiresFinalizedPublicationRecovery
import moe.ouom.neriplayer.core.download.policy.publication.isFinalizedDownloadedMetadata
import moe.ouom.neriplayer.core.download.policy.publication.isUnfinalizedDownloadedMetadata
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.metadataForAudioEntry
import moe.ouom.neriplayer.core.download.storage.recovery.tryDownloadStorageRecovery
import moe.ouom.neriplayer.core.player.download.*
import moe.ouom.neriplayer.core.player.download.transfer.AudioDownloadTransferPolicy
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedAudioMetadata
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.download.execution.FinalizedDownloadPublicationResult
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

internal const val METADATA_POST_PROCESSING_PARALLELISM = 2

internal const val STARTUP_ARTIFACT_RECOVERY_YIELD_BATCH_SIZE = 16

private const val PENDING_AUDIO_RECOVERY_PARALLELISM = 8

private data class SourcePendingCleanup(
    val failedCount: Int = 0,
    val failedSummary: PendingDownloadRecoverySummary? = null
)

private suspend fun readSourceArtifactRootKey(context: Context, directoryUri: String?): String? {
    return runCatching {
        ManagedDownloadStorage.snapshotRootKeyForOperation(
            context = context,
            directoryUri = directoryUri,
            useDefaultRootWhenDirectoryUriMissing = true
        )
    }.getOrElse { error ->
        if (error is CancellationException) {
            throw error
        }
        NPLogger.w(
            TAG,
            "读取迁移源 artifact 根身份失败，保留 pending 凭据: " +
                "directoryUri=$directoryUri, error=${error.message}",
            error
        )
        null
    }
}

internal class DownloadArtifactRecovery(
    private val admission: DownloadAdmission,
    private val catalogPublication: DownloadCatalogPublication,
    private val downloadAdmissionGate: DownloadAdmissionGate,
    private val downloadRuntime: DownloadRuntime,
    private val downloadedAudioMetadataStore: DownloadedAudioMetadataStore,
    private val finalization: DownloadFinalization,
    private val finalizedPublication: DownloadFinalizedPublication,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val recoveryLease: DownloadRecoveryLease,
    private val scope: CoroutineScope,
    private val startupRecoveryState: DownloadStartupRecoveryState,
    private val downloadOptimisticCatalogEntry: DownloadOptimisticCatalogEntry,
    private val downloadExistingAudio: DownloadExistingAudio
) {
    internal suspend fun recoverPendingAudioWritesFromRoot(
        context: Context,
        directoryMutationLeaseOwned: Boolean = false,
        directoryUri: String? = null,
        admissionTicket: Long? = downloadAdmissionGate.openTicketOrNull()
    ): PendingDownloadRecoverySummary {
        if (
            admissionTicket != null &&
                !admission.isDownloadAdmissionTicketCurrent(context, admissionTicket)
        ) {
            return PendingDownloadRecoverySummary(
                leaseAcquired = directoryMutationLeaseOwned
            )
        }
        // 迁移源可能是应用私有目录，此时 URI 本来就是 null，仍要按源根目录恢复
        val sourceRootRecovery = directoryMutationLeaseOwned
        val cancelledSourceCleanup = if (sourceRootRecovery) {
            cleanupCancelledSourcePendingAudio(context, directoryUri, admissionTicket)
        } else {
            SourcePendingCleanup()
        }
        cancelledSourceCleanup.failedSummary?.let { return it }
        val pendingScan = runCatching {
            ManagedDownloadStorage.scanPendingAudioWrites(
                context = context,
                forceRefresh = true,
                directoryUri = directoryUri,
                useDefaultRootWhenDirectoryUriMissing = sourceRootRecovery
            )
        }.getOrElse { error ->
            if (error is CancellationException) {
                throw error
            }
            NPLogger.w(TAG, "读取 pending 音频失败，保留文件等待下次启动: ${error.message}", error)
            return PendingDownloadRecoverySummary(
                leaseAcquired = directoryMutationLeaseOwned,
                initialScanComplete = false
            )
        }
        val pendingAudioWrites = pendingScan.entries
        val sourceArtifactRootKey = if (sourceRootRecovery) {
            readSourceArtifactRootKey(context, directoryUri)
        } else {
            null
        }
        if (
            sourceRootRecovery &&
                pendingAudioWrites.isNotEmpty() &&
                sourceArtifactRootKey == null
        ) {
            NPLogger.w(
                TAG,
                "迁移源 artifact 根身份不可用，跳过 pending 提升并等待重试: " +
                    "count=${pendingAudioWrites.size}"
            )
            return PendingDownloadRecoverySummary(
                leaseAcquired = directoryMutationLeaseOwned,
                initialScanComplete = pendingScan.isComplete,
                discoveredAudioCount = pendingAudioWrites.size,
                failedAudioCount = pendingAudioWrites.size
            )
        }
        val attemptedAudioCount = AtomicInteger(0)
        val failedAudioCount = AtomicInteger(cancelledSourceCleanup.failedCount)
        val indexedPendingAudioWrites = pendingAudioWrites.withIndex().toList()
        val nextPendingAudioIndex = AtomicInteger(0)
        val workerCount = indexedPendingAudioWrites.size.coerceAtMost(
            PENDING_AUDIO_RECOVERY_PARALLELISM
        )
        coroutineScope {
            List(workerCount) {
                async(Dispatchers.IO) {
                    while (true) {
                        val index = nextPendingAudioIndex.getAndIncrement()
                        if (index >= indexedPendingAudioWrites.size) break
                        if (
                            admissionTicket != null &&
                                !admission.isDownloadAdmissionTicketCurrent(context, admissionTicket)
                        ) {
                            break
                        }
                        if (
                            index > 0 &&
                                index % STARTUP_ARTIFACT_RECOVERY_YIELD_BATCH_SIZE == 0
                        ) {
                            yield()
                        }
                        val pendingAudio = indexedPendingAudioWrites[index].value
                        attemptedAudioCount.incrementAndGet()
                        if (!recoverPendingAudioWrite(
                                context, pendingAudio, directoryUri, sourceRootRecovery,
                                sourceArtifactRootKey, admissionTicket
                            )
                        ) {
                            failedAudioCount.incrementAndGet()
                        }
                    }
                }
            }.awaitAll()
        }
        return PendingDownloadRecoverySummary(
            leaseAcquired = directoryMutationLeaseOwned,
            initialScanComplete = pendingScan.isComplete,
            discoveredAudioCount = pendingAudioWrites.size,
            attemptedAudioCount = attemptedAudioCount.get(),
            failedAudioCount = failedAudioCount.get()
        )
    }

    internal suspend fun recoverUnfinalizedPublishedAudioFromRoot(
        context: Context,
        admissionTicket: Long? = downloadAdmissionGate.openTicketOrNull()
    ) {
        if (
            admissionTicket != null &&
                !admission.isDownloadAdmissionTicketCurrent(context, admissionTicket)
        ) {
            return
        }
        val snapshot = runCatching {
            ManagedDownloadStorage.buildDownloadLibrarySnapshot(
                context = context,
                forceRefresh = true,
                includeMetadataLessAudioForLegacyUpgrade = true
            )
        }.getOrElse { error ->
            if (error is CancellationException) {
                throw error
            }
            NPLogger.w(TAG, "读取待收尾下载音频失败，等待下次恢复: ${error.message}", error)
            return
        }
        val recoverableAudioEntries = (
            snapshot.audioEntries + snapshot.audioEntriesWithoutMetadata
            ).distinctBy(StoredEntry::reference)
        val settledPublications = SettledPublications.read(context)
        for ((index, audio) in recoverableAudioEntries.withIndex()) {
            if (
                admissionTicket != null &&
                    !admission.isDownloadAdmissionTicketCurrent(context, admissionTicket)
            ) {
                return
            }
            if (
                index > 0 &&
                    index % STARTUP_ARTIFACT_RECOVERY_YIELD_BATCH_SIZE == 0
            ) {
                yield()
            }
            val metadata = metadataForAudioEntry(snapshot, audio)
                ?: downloadedAudioMetadataStore.read(context, audio)
                ?: continue
            val song = buildSongFromDurableMetadata(audio, metadata) ?: continue
            if (settledPublications.contains(song.stableKey(), metadata)) continue
            runCatching {
                val mutationAdmitted = admission.admitArtifactRecoveryMutation(
                    context = context,
                    admissionTicket = admissionTicket
                ) {
                    downloadRuntime.withSongExecutionLock(song.stableKey()) {
                        recoverUnfinalizedPublishedAudioLocked(context, song, audio, admissionTicket)
                    }
                }
                if (!mutationAdmitted) {
                    return@runCatching
                }
            }.onFailure { error ->
                if (error is CancellationException) {
                    throw error
                }
                NPLogger.w(
                    TAG,
                    "恢复未最终化已发布音频失败，保留等待重试: " +
                        "song=${song.name}, file=${audio.name}, error=${error.message}",
                    error
                )
            }
        }
    }

    internal suspend fun prepareFinalizedPublicationArtifactLease(
        context: Context,
        song: SongItem,
        operationId: String?
    ): ManagedDownloadArtifactPublicationLease? {
        val normalizedOperationId = operationId?.trim()?.takeIf(String::isNotBlank)
        val recoveryClaim = recoveryLease.claimArtifactForRecovery(
            context = context,
            song = song,
            operationId = normalizedOperationId
        ) ?: return null
        val publicationLease = recoveryClaim.claim.finalizedPublicationLeaseOrNull()
        return publicationLease.also { lease ->
            if (lease == null) {
                NPLogger.d(
                    TAG,
                    "恢复最终发布遇到新的 artifact owner，保留等待接管者收口: " +
                        "song=${song.name}, operationId=$normalizedOperationId"
                )
            }
        }
    }

    internal fun repairFinalizedDownloadedCoversFromRoot(
        context: Context,
        admissionTicket: Long? = downloadAdmissionGate.openTicketOrNull()
    ) {
        val appContext = context.applicationContext
        if (!startupRecoveryState.finalizedCoverRepair.tryBegin()) {
            return
        }
        scope.launch {
            var directoryMutationLease: AutoCloseable? = null
            try {
                if (
                    admissionTicket == null ||
                        !admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)
                ) {
                    return@launch
                }
                if (appContext.currentDownloadNetworkTypeOrNull() != TrafficNetworkType.WIFI) {
                    return@launch
                }
                directoryMutationLease =
                    ManagedDownloadDirectoryMutationFence.acquireRecoveryLeaseOrNull(
                        appContext
                    )
                if (directoryMutationLease == null) {
                    NPLogger.d(
                        TAG,
                        "目录迁移占用封面恢复入口，保留封面修复凭据"
                    )
                    return@launch
                }
                if (!admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)) {
                    NPLogger.d(
                        TAG,
                        "下载清空栅栏在封面恢复取租约后生效，保留封面修复凭据"
                    )
                    return@launch
                }
                val snapshot = runCatching {
                    // 封面目录整个列一次，好过每首歌单独查一次封面还在不在
                    ManagedDownloadStorage.refreshDownloadSidecarSnapshot(
                        context = appContext,
                        snapshot = ManagedDownloadStorage.buildDownloadLibrarySnapshot(
                            context = appContext,
                            forceRefresh = false
                        )
                    )
                }.getOrElse { error ->
                    if (error is CancellationException) throw error
                    NPLogger.w(TAG, "读取下载快照失败，推迟封面修复: ${error.javaClass.simpleName}")
                    return@launch
                }
                val candidates = snapshot.audioEntries.mapNotNull { audio ->
                    missingCoverCandidate(appContext, snapshot, audio)
                }
                if (candidates.isEmpty()) {
                    return@launch
                }
                val nextCandidateIndex = AtomicInteger(0)
                val coverRepaired = AtomicBoolean(false)
                coroutineScope {
                    List(
                        size = minOf(METADATA_POST_PROCESSING_PARALLELISM, candidates.size)
                    ) {
                        async {
                            while (true) {
                                val candidate = candidates.getOrNull(nextCandidateIndex.getAndIncrement())
                                    ?: return@async
                                if (
                                    !admission.isDownloadAdmissionTicketCurrent(
                                        appContext,
                                        admissionTicket
                                    )
                                ) {
                                    return@async
                                }
                                val (song, audio) = candidate
                                val mutationAdmitted = admission.admitArtifactRecoveryMutation(
                                    context = appContext,
                                    admissionTicket = admissionTicket
                                ) {
                                    tryDownloadStorageRecovery("修复下载封面") {
                                        downloadRuntime.withSongExecutionLock(song.stableKey()) {
                                            repairFinalizedDownloadedCoverLocked(appContext, song, audio, coverRepaired)
                                        }
                                    }
                                }
                                if (!mutationAdmitted) {
                                    return@async
                                }
                            }
                        }
                    }.awaitAll()
                }
                if (
                    !coverRepaired.get() ||
                        !admission.isDownloadAdmissionTicketCurrent(appContext, admissionTicket)
                ) {
                    return@launch
                }
                catalogPublication.scheduleCatalogReconcile(appContext, forceRefresh = true)
            } finally {
                directoryMutationLease?.close()
                startupRecoveryState.finalizedCoverRepair.finish()
            }
        }
    }

    private suspend fun cleanupCancelledSourcePendingAudio(context: Context, directoryUri: String?, admissionTicket: Long?): SourcePendingCleanup {
        var cancelledSourceCleanupFailedCount = 0
        val cancelledOperations = runCatching {
            DownloadExecutionRoomStore.listByStatesAnyLibrary(
                context = context,
                states = listOf("CANCEL_REQUESTED", "CANCELLED")
            ).map { entry ->
                CancelledPendingDownloadOperation(
                    stableKey = entry.request.song.stableKey(),
                    operationId = entry.request.operationId
                )
            }
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            NPLogger.w(
                TAG,
                "读取源目录取消 operation 失败，保留 pending 凭据: ${error.message}",
                error
            )
            cancelledSourceCleanupFailedCount = 1
            emptyList()
        }
        if (cancelledOperations.isNotEmpty()) {
            var cleanup = StartupRecoveryResult(
                failedCount = cancelledOperations.size
            )
            val cleanupAdmitted = admission.admitArtifactRecoveryMutation(
                context = context,
                admissionTicket = admissionTicket
            ) {
                cleanup = runCatching {
                    ManagedDownloadStorage.cleanupCancelledPendingDownloadArtifacts(
                        context = context,
                        operations = cancelledOperations,
                        directoryUri = directoryUri,
                        useDefaultRootWhenDirectoryUriMissing = true
                    )
                }.getOrElse { error ->
                    if (error is CancellationException) throw error
                    NPLogger.w(
                        TAG,
                        "迁移前源目录取消 pending 清理失败，保留凭据: ${error.message}",
                        error
                    )
                    StartupRecoveryResult(
                        failedCount = cancelledOperations.size
                    )
                }
            }
            if (!cleanupAdmitted) {
                NPLogger.d(
                    TAG,
                    "下载清空准入已失效，延后迁移前源目录取消 pending 清理"
                )
                return SourcePendingCleanup(failedSummary = PendingDownloadRecoverySummary(
                    leaseAcquired = true,
                    initialScanComplete = false,
                    discoveredAudioCount = cancelledOperations.size,
                    failedAudioCount = cancelledOperations.size.coerceAtLeast(1)
                ))
            }
            cancelledSourceCleanupFailedCount += cleanup.failedCount
            if (cleanup.failedCount > 0) {
                NPLogger.w(
                    TAG,
                    "迁移前源目录仍有取消 pending 未确认清理: " +
                        "operations=${cancelledOperations.size}, " +
                        "failed=${cleanup.failedCount}"
                )
            }
        }
        return SourcePendingCleanup(failedCount = cancelledSourceCleanupFailedCount)
    }

    private suspend fun promoteSourcePendingAudioLocked(
        context: Context,
        pendingAudio: StoredEntry,
        song: SongItem,
        metadata: DownloadedAudioMetadata,
        directoryUri: String?,
        sourceArtifactRootKey: String?
    ): Boolean {
        val normalizedOperationId = metadata.operationId
            ?.trim()
            ?.takeIf(String::isNotBlank)
        val operationState = normalizedOperationId?.let { operationId ->
            DownloadExecutionRoomStore.state(context, operationId)
        }
        if (
            operationState == "CANCEL_REQUESTED" ||
                operationState == "CANCELLED" ||
                operationState == "STOPPED"
        ) {
            NPLogger.d(
                TAG,
                "迁移前 pending 收尾遇到取消状态，保留半成品等待取消清理: " +
                    "song=${song.name}, operationId=$normalizedOperationId, " +
                    "state=$operationState"
            )
            return false
        }
        if (normalizedOperationId != null && operationState != null) {
            val journalReady = if (
                operationState == "CORE_COMMITTED" ||
                    operationState == "ASSETS_ENRICHING" ||
                    operationState == "DEGRADED_COMPLETE" ||
                    operationState == "COMPLETED"
            ) {
                true
            } else {
                DownloadExecutionRoomStore.markCommitting(
                    context = context,
                    operationId = normalizedOperationId
                )
                val recovery =
                    DownloadExecutionRoomStore.reconcileCoreCommitJournal(
                        context = context,
                        operationId = normalizedOperationId,
                        stableKey = song.stableKey(),
                        coreMetadataDurable = true
                    )
                recovery.outcome ==
                    CoreCommitJournalRecovery.Outcome.COMMITTED
            }
            if (!journalReady) {
                NPLogger.w(
                    TAG,
                    "迁移前 pending core journal 未确认，保留半成品等待恢复: " +
                        "song=${song.name}, operationId=$normalizedOperationId, " +
                        "state=$operationState"
                )
                return false
            }
        }
        val promoted = ManagedDownloadStorage.promoteCoreCommittedPendingAudio(
            context = context,
            audio = pendingAudio,
            directoryUri = directoryUri,
            promotePendingMetadata = true,
            useDefaultRootWhenDirectoryUriMissing = true
        )
        if (promoted == null || promoted.isPendingAudioWrite) {
            NPLogger.w(
                TAG,
                "迁移前源目录 pending 音频未能原子提升，保留凭据: " +
                    "song=${song.name}, file=${pendingAudio.name}"
            )
        } else {
            val artifactLeaseId = normalizedOperationId
                ?.let { operationId ->
                    DownloadExecutionRoomStore.read(context, operationId)
                        ?.artifactLeaseId
                }
                ?: managedDownloadArtifactCoordinator.currentLeaseId(
                    context = context,
                    song = song,
                    rootKeyOverride = sourceArtifactRootKey
                )
            val artifactCommitResult = runCatching {
                managedDownloadArtifactCoordinator.markCoreCommitted(
                    context = context,
                    song = song,
                    storedAudio = promoted,
                    expectedLeaseId = artifactLeaseId,
                    rootKeyOverride = sourceArtifactRootKey
                )
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "迁移前 pending 提升后写入 artifact 状态失败，保留恢复入口: " +
                        "song=${song.name}, error=${error.message}",
                    error
                )
            }.getOrNull()
            val artifactCommitted = artifactCommitResult?.isApplied == true
            if (artifactCommitted) {
                return true
            } else {
                NPLogger.w(
                    TAG,
                    "迁移前 pending 提升后的 artifact 状态未确认，保留恢复入口: " +
                        "song=${song.name}, result=$artifactCommitResult"
                )
            }
        }
        return false
    }

    private suspend fun recoverPendingAudioWrite(
        context: Context,
        pendingAudio: StoredEntry,
        directoryUri: String?,
        sourceRootRecovery: Boolean,
        sourceArtifactRootKey: String?,
        admissionTicket: Long?
    ): Boolean {
        var itemResolved = false
        val result = runCatching {
            val metadata = if (sourceRootRecovery) {
                ManagedDownloadStorage.readDownloadedMetadataFromRoot(
                    context = context,
                    audio = pendingAudio,
                    directoryUri = directoryUri,
                    preferPendingMetadata = true,
                    useDefaultRootWhenDirectoryUriMissing = sourceRootRecovery
                )
            } else {
                downloadedAudioMetadataStore.read(context, pendingAudio)
            } ?: return@runCatching
            val song = buildSongFromDurableMetadata(pendingAudio, metadata)
                ?: return@runCatching
            val mutationAdmitted = admission.admitArtifactRecoveryMutation(
                context = context,
                admissionTicket = admissionTicket
            ) {
                downloadRuntime.withSongExecutionLock(song.stableKey()) {
                    if (!DownloadExecutionRoomStore.isArtifactRecoveryAllowed(
                            context, metadata.operationId
                        )
                    ) return@withSongExecutionLock
                    if (sourceRootRecovery) {
                        itemResolved = promoteSourcePendingAudioLocked(
                            context, pendingAudio, song, metadata, directoryUri, sourceArtifactRootKey
                        )
                        return@withSongExecutionLock
                    }
                    val currentMetadata = downloadedAudioMetadataStore.read(context, pendingAudio)
                        ?: return@withSongExecutionLock
                    if (isFinalizedDownloadedMetadata(currentMetadata)) {
                        itemResolved = publishRecoveredPendingAudioLocked(
                            context, song, pendingAudio, currentMetadata, admissionTicket
                        )
                        return@withSongExecutionLock
                    }
                    val artifactLeaseId = currentMetadata.operationId
                        ?.let { operationId ->
                            DownloadExecutionRoomStore.read(context, operationId)
                                ?.artifactLeaseId
                        }
                        ?: managedDownloadArtifactCoordinator.currentLeaseId(context, song)
                    NPLogger.d(
                        TAG,
                        "从 pending 音频恢复元信息收尾: " +
                            "song=${song.name}, file=${pendingAudio.name}"
                    )
                    finalization.finalizeCompletedDownload(
                        context = context,
                        song = song,
                        operationId = currentMetadata.operationId,
                        expectedArtifactLeaseId = artifactLeaseId,
                        storedAudioHint = pendingAudio,
                        allowMissingTask = true,
                        directoryMutationLeaseOwned = sourceRootRecovery,
                        directoryUri = directoryUri,
                        admissionTicket = admissionTicket,
                        admissionAlreadyHeld = true
                    )
                    // finalize 可能因为 Provider 暂不可用只保留 pending 凭据。
                    // 不能把“调用返回”误记成“物理文件已正式发布”，否则迁移
                    // 会提前放行，下一次扫描又会重新遇到同一个 pending
                    val resolvedAudio = ManagedDownloadStorage.findDownloadedAudio(
                        context = context,
                        song = song,
                        forceRefresh = true
                    )
                    itemResolved = resolvedAudio != null &&
                        !resolvedAudio.isPendingAudioWrite
                    if (!itemResolved) {
                        NPLogger.w(
                            TAG,
                            "pending 收尾返回但正式文件仍未确认，保留恢复凭据: " +
                                "song=${song.name}, file=${pendingAudio.name}"
                        )
                    }
                }
            }
            if (!mutationAdmitted) return@runCatching
        }.onFailure { error ->
            if (error is CancellationException) throw error
            NPLogger.w(
                TAG,
                "恢复 pending 音频失败，保留等待重试: " +
                    "file=${pendingAudio.name}, error=${error.message}",
                error
            )
        }
        return result.isSuccess && itemResolved
    }

    private suspend fun publishRecoveredPendingAudioLocked(
        context: Context,
        song: SongItem,
        pendingAudio: StoredEntry,
        currentMetadata: DownloadedAudioMetadata,
        admissionTicket: Long?
    ): Boolean {
        val publicationLease =
            prepareFinalizedPublicationArtifactLease(
                context = context,
                song = song,
                operationId = currentMetadata.operationId
            ) ?: return false
        val publicationResult = finalizedPublication.publishFinalizedDownload(
            context = context,
            song = song,
            storedAudio = pendingAudio,
            sidecarReferences = null,
            expectedAttemptId = null,
            operationId = currentMetadata.operationId,
            expectedArtifactLeaseId = publicationLease.leaseId,
            allowMissingTask = true,
            admissionTicket = admissionTicket
        )
        return when (publicationResult) {
            FinalizedDownloadPublicationResult.PUBLISHED -> true

            FinalizedDownloadPublicationResult.STALE -> {
                NPLogger.d(
                    TAG,
                    "pending 音频最终发布已被新代次接管: " +
                        "song=${song.name}, file=${pendingAudio.name}"
                )
                true
            }

            FinalizedDownloadPublicationResult.RECOVERY_REQUIRED -> {
                NPLogger.w(
                    TAG,
                    "pending 音频已有完成凭据但提升未确认，保留等待恢复: " +
                        "song=${song.name}, file=${pendingAudio.name}"
                )
                false
            }
        }
    }

    private suspend fun recoverUnfinalizedPublishedAudioLocked(
        context: Context,
        song: SongItem,
        audio: StoredEntry,
        admissionTicket: Long?
    ) {
        val currentMetadata = downloadedAudioMetadataStore.read(context, audio)
            ?: return
        if (!DownloadExecutionRoomStore.isArtifactRecoveryAllowed(
                context, currentMetadata.operationId
            )
        ) return
        val operationState = currentMetadata.operationId
            ?.let { operationId -> DownloadExecutionRoomStore.state(context, operationId) }
        val artifactState = managedDownloadArtifactCoordinator.currentState(context, song)
            ?.name
            ?: currentMetadata.artifactState
        val metadataFinalized = isFinalizedDownloadedMetadata(currentMetadata)
        val recoveryLeaseOwned = metadataFinalized &&
            artifactState == "DOWNLOADING" &&
            managedDownloadArtifactCoordinator.currentLeaseIdsAnyRoot(
                context = context,
                song = song
            ).contains(
                finalizedPublicationRecoveryLeaseOwnerId(
                    stableKey = song.stableKey(),
                    operationId = currentMetadata.operationId
                )
            )
        if (
            metadataFinalized &&
                requiresFinalizedPublicationRecovery(
                    metadataFinalized = true,
                    operationState = operationState,
                    artifactState = artifactState,
                    recoveryLeaseOwned = recoveryLeaseOwned
                )
        ) {
            val publicationLease = prepareFinalizedPublicationArtifactLease(
                context = context,
                song = song,
                operationId = currentMetadata.operationId
            ) ?: return
            val publicationResult = finalizedPublication.publishFinalizedDownload(
                context = context,
                song = song,
                storedAudio = audio,
                sidecarReferences = null,
                expectedAttemptId = null,
                operationId = currentMetadata.operationId,
                expectedArtifactLeaseId = publicationLease.leaseId,
                allowMissingTask = true,
                admissionTicket = admissionTicket
            )
            if (publicationResult.requiresRecovery) {
                NPLogger.w(
                    TAG,
                    "恢复完成凭据后的发布失败，保留等待重试: " +
                        "song=${song.name}, file=${audio.name}"
                )
            }
            return
        }
        if (!isUnfinalizedDownloadedMetadata(currentMetadata)) {
            return
        }
        val artifactLeaseId = currentMetadata.operationId
            ?.let { operationId ->
                DownloadExecutionRoomStore.read(context, operationId)?.artifactLeaseId
            }
            ?: managedDownloadArtifactCoordinator.currentLeaseId(context, song)
        finalization.finalizeCompletedDownload(
            context = context,
            song = song,
            operationId = currentMetadata.operationId,
            expectedArtifactLeaseId = artifactLeaseId,
            storedAudioHint = audio,
            allowMissingTask = true,
            admissionTicket = admissionTicket,
            admissionAlreadyHeld = true
        )
    }

    private suspend fun missingCoverCandidate(
        appContext: Context,
        snapshot: DownloadLibrarySnapshot,
        audio: StoredEntry
    ): Pair<SongItem, StoredEntry>? {
        val metadata = metadataForAudioEntry(snapshot, audio) ?: tryDownloadStorageRecovery("读取封面元数据") {
            downloadedAudioMetadataStore.read(appContext, audio)
        } ?: return null
        if (!isFinalizedDownloadedMetadata(metadata)) return null
        val song = buildSongFromDurableMetadata(audio, metadata) ?: return null
        if (AudioDownloadTransferPolicy.buildCoverDownloadCandidateUrls(song).isEmpty()) return null
        val recordedCover = withRecordedCover(song, audio, metadata).coverPath
        val coverPresent = ManagedDownloadArtifactPlanner.trustedMetadataReference(recordedCover, snapshot) != null
        return if (coverPresent) null else song to audio
    }

    // 启动时内存目录可能尚未恢复，封面以 sidecar 记录为准；
    // 否则每次启动都会把全部封面当成缺失，重写所有 sidecar 并整库重扫
    private fun withRecordedCover(
        song: SongItem,
        audio: StoredEntry,
        metadata: DownloadedAudioMetadata
    ): DownloadedSong {
        val optimistic = downloadOptimisticCatalogEntry.buildOptimisticDownloadedSongImpl(song, audio)
        return optimistic.copy(coverPath = optimistic.coverPath ?: metadata.coverPath)
    }

    private suspend fun repairFinalizedDownloadedCoverLocked(
        appContext: Context,
        song: SongItem,
        audio: StoredEntry,
        coverRepaired: AtomicBoolean
    ) {
        val currentMetadata =
            downloadedAudioMetadataStore.read(appContext, audio)
                ?: return
        if (!isFinalizedDownloadedMetadata(currentMetadata)) {
            return
        }
        val beforeRepair = withRecordedCover(song, audio, currentMetadata)
        val repaired = downloadExistingAudio.repairDownloadedCoverIfMissing(
            context = appContext,
            song = song,
            downloadedSong = beforeRepair
        )
        if (repaired.coverPath != beforeRepair.coverPath) {
            coverRepaired.set(true)
            downloadRuntime.publishOptimisticDownloadedSongs(
                appContext,
                listOf(repaired)
            )
        }
    }
}
