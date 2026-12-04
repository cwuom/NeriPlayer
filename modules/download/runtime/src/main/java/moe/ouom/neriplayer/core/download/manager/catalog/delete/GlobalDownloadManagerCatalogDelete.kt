package moe.ouom.neriplayer.core.download.manager.catalog.delete

import android.content.Context
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadedSongDeleteSession
import moe.ouom.neriplayer.core.download.FastIndexPersistenceRequest
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.artifact.ManagedDownloadArtifactCoordinator
import moe.ouom.neriplayer.core.download.catalog.PersistentDownloadedSongDeleteIntentStore
import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadDeleteReferenceIndex
import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadFullDeletePlan
import moe.ouom.neriplayer.core.download.cleanup.ManagedDownloadSongDeletePlan
import moe.ouom.neriplayer.core.download.cleanup.mergeManagedRequestedReferences
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.index.ManagedLibraryFastIndexMutationResult
import moe.ouom.neriplayer.core.download.manager.batch.DOWNLOAD_CLEAR_FENCE_WAIT_POLL_MS
import moe.ouom.neriplayer.core.download.manager.batch.DOWNLOAD_CLEAR_FENCE_WAIT_TIMEOUT_MS
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearCoordinator
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearFence
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearRecovery
import moe.ouom.neriplayer.core.download.manager.batch.clearPersistedDownloadClearProgress
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.catalog.findConfirmedMissingDownloadedSongs
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.DownloadCatalogScan
import moe.ouom.neriplayer.core.download.manager.state.DownloadCatalogPersistenceState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.ownership.AudioDownloadOperationRegistry
import moe.ouom.neriplayer.core.download.policy.remoteSourceStableKeyOrNull
import moe.ouom.neriplayer.core.download.policy.resolveConfirmedFullLibraryDeleteResult
import moe.ouom.neriplayer.core.download.policy.resolveDownloadedSongDeleteResult
import moe.ouom.neriplayer.core.download.policy.resolveFullLibraryRemainingReferences
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeletePhase
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeleteResult

private const val DELETE_PROGRESS_REFERENCE_STEP = 32

private class DeletedReferences(var requestedReferences: Set<String>) {
    var deletedReferences: Set<String> = emptySet()
    var snapshotComplete = false
    var verifiedRemainingReferences: Set<String>? = null
}

private data class DeleteArtifactCleanup(
    val artifactCleanupComplete: Boolean,
    val fastIndexCleanupComplete: Boolean,
    val artifactCleanupSummary: String,
    val fastIndexFailureCount: Int
)

internal class DownloadCatalogDeleteFiles(
    private val audioOperations: AudioDownloadOperationRegistry,
    private val catalogDeletion: DownloadCatalogDeletion,
    private val catalogPersistence: DownloadCatalogPersistenceState<FastIndexPersistenceRequest>,
    private val catalogPublication: DownloadCatalogPublication,
    private val catalogScan: DownloadCatalogScan,
    private val clearCoordinator: DownloadClearCoordinator,
    private val clearFence: DownloadClearFence,
    private val clearRecovery: DownloadClearRecovery,
    private val downloadedSongCatalog: DownloadedSongCatalogState,
    private val managedDownloadArtifactCoordinator: ManagedDownloadArtifactCoordinator,
    private val taskStore: DownloadTaskStore,
    private val port: DownloadCatalogDeleteFilesPort
) {
    internal suspend fun deleteDownloadedSongsOnIo(
        appContext: Context,
        session: DownloadedSongDeleteSession
    ): DownloadedSongDeleteResult {
        val startedAtMs = SystemClock.elapsedRealtime()
        val targetSongs = session.targetSongs
        val deletesEntireCatalog = session.fullLibraryDelete
        val confirmedDeletedReferences = ConcurrentHashMap.newKeySet<String>()
        fun interruptedResult() = resolveConfirmedFullLibraryDeleteResult(
            targetSongs = targetSongs,
            snapshotComplete = false,
            requestedReferences = confirmedDeletedReferences,
            deletedReferences = confirmedDeletedReferences,
            fallback = DownloadedSongDeleteResult(
                emptyList(), targetSongs,
                physicalCleanupPending = deletesEntireCatalog && session.deleteIntentDurable
            )
        )
        try {
            prepareDownloadedSongDeletion(appContext, session, targetSongs, deletesEntireCatalog)?.let { return it }
            catalogDeletion.updateDownloadedSongDeleteProgress(
                session = session,
                phase = DownloadedSongDeletePhase.READING_DELETE_PLAN
            )
            val fullLibraryDeletePlan = buildFullLibraryDeletionPlan(appContext, targetSongs, deletesEntireCatalog)
            val deletePlans = if (deletesEntireCatalog) {
                emptyList()
            } else {
                buildManagedDownloadDeletePlans(
                    context = appContext,
                    songs = targetSongs
                )
            }
            val deletion = deleteAndVerifyReferences(
                appContext, session, targetSongs, deletesEntireCatalog, fullLibraryDeletePlan,
                deletePlans, confirmedDeletedReferences
            )
            val remainingReferences = deletion.verifiedRemainingReferences
                ?: (deletion.requestedReferences - deletion.deletedReferences)
            val deletionResult = resolvePhysicalDeletionResult(
                appContext, session, targetSongs, deletesEntireCatalog, deletePlans,
                deletion.requestedReferences, deletion.deletedReferences, remainingReferences,
                deletion.snapshotComplete
            )
            val fullLibrarySnapshotIncomplete = deletesEntireCatalog && !deletion.snapshotComplete
            val cleanup = removeDeleteArtifactRecords(
                appContext, deletesEntireCatalog, deletionResult, remainingReferences, fullLibrarySnapshotIncomplete
            )
            settleCatalogAfterPhysicalDeletion(
                appContext, session, deletesEntireCatalog, deletionResult, remainingReferences,
                fullLibrarySnapshotIncomplete, cleanup
            )
            return reportPhysicalDeleteResult(
                appContext, session, startedAtMs, targetSongs, deletesEntireCatalog, deletionResult,
                remainingReferences, fullLibrarySnapshotIncomplete, deletion, cleanup, fullLibraryDeletePlan
            )
        } catch (error: CancellationException) {
            val result = interruptedResult()
            catalogDeletion.updateDownloadedSongDeleteProgress(
                session = session,
                phase = DownloadedSongDeletePhase.FAILED,
                failedReferenceCount = targetSongs.size
            )
            catalogDeletion.settleDownloadedSongDeleteSession(
                context = appContext,
                session = session,
                deletedSongs = result.deletedSongs,
                restoredSongs = result.failedSongs
            )
            catalogPublication.scheduleCatalogReconcile(appContext, forceRefresh = true)
            throw error
        } catch (error: Exception) {
            val result = interruptedResult()
            catalogDeletion.updateDownloadedSongDeleteProgress(
                session = session,
                phase = DownloadedSongDeletePhase.FAILED,
                failedReferenceCount = targetSongs.size
            )
            catalogDeletion.settleDownloadedSongDeleteSession(
                context = appContext,
                session = session,
                deletedSongs = result.deletedSongs,
                restoredSongs = result.failedSongs
            )
            catalogPublication.scheduleCatalogReconcile(appContext, forceRefresh = true)
            NPLogger.e(TAG, "删除下载文件失败: ${error.message}", error)
            return result
        }
    }

    private suspend fun prepareDownloadedSongDeletion(
        appContext: Context,
        session: DownloadedSongDeleteSession,
        targetSongs: List<DownloadedSong>,
        deletesEntireCatalog: Boolean
    ): DownloadedSongDeleteResult? {
        if (deletesEntireCatalog && !session.deleteIntentDurable) {
            catalogDeletion.updateDownloadedSongDeleteProgress(
                session = session,
                phase = DownloadedSongDeletePhase.FAILED,
                failedReferenceCount = targetSongs.size
            )
            catalogDeletion.settleDownloadedSongDeleteSession(
                context = appContext,
                session = session,
                deletedSongs = emptyList(),
                restoredSongs = targetSongs
            )
            catalogPublication.scheduleCatalogReconcile(appContext, forceRefresh = true)
            NPLogger.e(
                TAG,
                "全选删除因恢复意图未落盘而延后，避免无凭据物理删除"
            )
            return DownloadedSongDeleteResult(
                deletedSongs = emptyList(),
                failedSongs = targetSongs
            )
        }
        catalogDeletion.updateDownloadedSongDeleteProgress(
            session = session,
            phase = DownloadedSongDeletePhase.STOPPING_DOWNLOADS
        )
        if (deletesEntireCatalog) {
            NPLogger.d(
                TAG,
                "全选删除下载目录，先取消活动下载并保留清理标记直到收敛: songs=${targetSongs.size}"
            )
            val cancellationSettled = withTimeoutOrNull(
                DOWNLOAD_CLEAR_FENCE_WAIT_TIMEOUT_MS.milliseconds
            ) {
                session.clearJob?.join() ?: clearCoordinator.cancelAllDownloadTasksAndWait()
                while (!clearRecovery.isFullLibraryDeleteCancellationSettled(appContext)) {
                    delay(DOWNLOAD_CLEAR_FENCE_WAIT_POLL_MS.milliseconds)
                }
                true
            } == true
            if (!cancellationSettled) {
                catalogDeletion.updateDownloadedSongDeleteProgress(
                    session = session,
                    phase = DownloadedSongDeletePhase.WAITING_FOR_DOWNLOADS
                )
                // 旧 full-delete fence 可能是上一次进程留下的恢复任务。不能在
                // 持有目录 mutation lease 时无限等待它，更不能与其并发删除文件
                catalogDeletion.settleDownloadedSongDeleteSession(
                    context = appContext,
                    session = session,
                    deletedSongs = emptyList(),
                    restoredSongs = targetSongs
                )
                NPLogger.w(
                    TAG,
                    "全选删除仍在等待旧下载清理，已保留恢复意图重试: " +
                        "timeoutMs=$DOWNLOAD_CLEAR_FENCE_WAIT_TIMEOUT_MS"
                )
                return DownloadedSongDeleteResult(
                    deletedSongs = emptyList(),
                    failedSongs = targetSongs,
                    physicalCleanupPending = true
                )
            }
        } else {
            val cancellationKeys = try {
                val durableKeys = DownloadExecutionRoomStore
                    .listOperationIdentitiesForStableKeys(appContext, session.deletionKeys)
                    .mapTo(linkedSetOf()) { identity -> identity.stableKey }
                val taskStatuses = taskStore.currentTasks().associate { task ->
                    task.song.stableKey() to task.status
                }
                val activeKeys = session.deletionKeys.filterTo(linkedSetOf()) { songKey ->
                    audioOperations.isSongDownloadActive(songKey)
                }
                selectDeletionCancellationKeys(
                    requestedKeys = session.deletionKeys,
                    taskStatuses = taskStatuses,
                    durableKeys = durableKeys,
                    activeKeys = activeKeys
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                NPLogger.w(TAG, "删除前读取下载 owner 失败，保守取消目标任务: ${error.message}", error)
                session.deletionKeys
            }
            port.requestDownloadTaskCancellation(cancellationKeys)?.join()
            val activeCancellationKeys =
                clearCoordinator.awaitDownloadCancellationsSettled(cancellationKeys)
            if (activeCancellationKeys.isNotEmpty()) {
                catalogDeletion.updateDownloadedSongDeleteProgress(
                    session = session,
                    phase = DownloadedSongDeletePhase.WAITING_FOR_DOWNLOADS
                )
                catalogDeletion.settleDownloadedSongDeleteSession(
                    context = appContext,
                    session = session,
                    deletedSongs = emptyList(),
                    restoredSongs = targetSongs
                )
                catalogPublication.scheduleCatalogReconcile(appContext, forceRefresh = true)
                return DownloadedSongDeleteResult(
                    deletedSongs = emptyList(),
                    failedSongs = targetSongs
                )
            }
        }
        return null
    }

    private suspend fun verifyFullLibraryDeletion(
        appContext: Context,
        session: DownloadedSongDeleteSession,
        targetSongs: List<DownloadedSong>,
        deletesEntireCatalog: Boolean,
        hasFullLibraryDeletePlan: Boolean,
        deletion: DeletedReferences,
        onDeleteAttemptFinished: (String, Boolean) -> Unit
    ) {
        if (deletesEntireCatalog && hasFullLibraryDeletePlan) {
            // 收尾协程可能在第一轮快照后刚好写出 pending。只做一次有界复查，
            // 在清空栅栏内把这类尾部引用一并删除，避免留下永久 .pending
            val verificationPlan = try {
                ManagedDownloadStorage.buildFullLibraryDeletePlan(appContext, targetSongs).takeIf { plan ->
                    PersistentDownloadedSongDeleteIntentStore.mergeOwnedReferences(
                        appContext, ManagedDownloadStorage.currentSnapshotCacheKey(appContext), plan.requestedReferences
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                NPLogger.w(
                    TAG,
                    "全选删除尾部快照读取失败，保留恢复意图: ${error.message}",
                    error
                )
                null
            }
            if (verificationPlan?.snapshotComplete == true) {
                deletion.snapshotComplete = true
                val verificationReferences = verificationPlan.requestedReferences
                val residualReferences = verificationReferences - deletion.deletedReferences
                deletion.requestedReferences = mergeManagedRequestedReferences(
                    listOf(deletion.requestedReferences, verificationReferences)
                )
                var residualDeleteFailed = false
                var residualDeletedReferences = emptySet<String>()
                if (residualReferences.isNotEmpty()) {
                    val residualDeleted = try {
                        ManagedDownloadStorage.deleteFullLibraryReferences(
                            context = appContext,
                            references = residualReferences,
                            onDeleteAttemptFinished = onDeleteAttemptFinished
                        )
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: Throwable) {
                        deletion.snapshotComplete = false
                        NPLogger.w(
                            TAG,
                            "全选删除尾部引用清理失败，保留恢复意图: ${error.message}",
                            error
                        )
                        residualDeleteFailed = true
                        emptySet()
                    }
                    residualDeletedReferences = residualDeleted
                    deletion.deletedReferences = deletion.deletedReferences + residualDeleted
                }
                catalogDeletion.updateDownloadedSongDeleteProgress(
                    session = session,
                    phase = DownloadedSongDeletePhase.VERIFYING_REFERENCES,
                    totalReferenceCount = deletion.requestedReferences.size,
                    completedReferenceCount = deletion.deletedReferences.size,
                    failedReferenceCount = (
                        deletion.requestedReferences.size - deletion.deletedReferences.size
                    ).coerceAtLeast(0)
                )
                if (!residualDeleteFailed) {
                    // 复查快照代表当前物理目录事实。即使另一轮幂等删除已经
                    // 抢先移除了对象，不能再用“本轮返回 deleted 为空”复活 catalog
                    // 复查快照可能仍返回第一轮已经删除的旧引用。两轮删除结果都
                    // 必须从快照中扣除，否则幂等删除会被误判成残留并复活歌曲
                    deletion.verifiedRemainingReferences = resolveFullLibraryRemainingReferences(
                        verificationReferences = verificationReferences,
                        deletedReferences = deletion.deletedReferences,
                        residualDeletedReferences = residualDeletedReferences
                    )
                }
                NPLogger.d(
                    TAG,
                    "全选删除完成尾部快照复查: " +
                        "discovered=${verificationReferences.size}, " +
                        "residual=${residualReferences.size}"
                )
            } else {
                deletion.snapshotComplete = false
                NPLogger.w(
                    TAG,
                    "全选删除尾部快照不完整，保留恢复意图等待下一轮"
                )
            }
        }
    }

    private suspend fun deleteAndVerifyReferences(
        appContext: Context,
        session: DownloadedSongDeleteSession,
        targetSongs: List<DownloadedSong>,
        deletesEntireCatalog: Boolean,
        fullLibraryDeletePlan: ManagedDownloadFullDeletePlan?,
        deletePlans: List<ManagedDownloadSongDeletePlan>,
        confirmedDeletedReferences: MutableSet<String>
    ): DeletedReferences {
        val deletion = DeletedReferences(mergeManagedRequestedReferences(
            deletePlans.map(ManagedDownloadSongDeletePlan::requestedReferences) +
                listOfNotNull(fullLibraryDeletePlan?.requestedReferences)
        ))
        NPLogger.d(
            TAG,
            "批量删除下载开始: songs=${targetSongs.size}, references=${deletion.requestedReferences.size}, " +
                "visible=${downloadedSongCatalog.songs.value.size}"
        )
        catalogDeletion.updateDownloadedSongDeleteProgress(
            session = session,
            phase = DownloadedSongDeletePhase.DELETING_REFERENCES,
            totalReferenceCount = deletion.requestedReferences.size
        )
        val completedReferenceCount = AtomicInteger(0)
        val failedReferenceCount = AtomicInteger(0)
        val attemptedReferenceCount = AtomicInteger(0)
        val progressPublishLock = Any()
        val onDeleteAttemptFinished: (String, Boolean) -> Unit = { reference, deleted ->
            if (deleted) {
                confirmedDeletedReferences += reference
                completedReferenceCount.incrementAndGet()
            } else {
                failedReferenceCount.incrementAndGet()
            }
            val attempted = attemptedReferenceCount.incrementAndGet()
            if (attempted == 1 || attempted % DELETE_PROGRESS_REFERENCE_STEP == 0 ||
                attempted == deletion.requestedReferences.size
            ) {
                synchronized(progressPublishLock) {
                    catalogDeletion.updateDownloadedSongDeleteProgress(
                        session = session,
                        phase = DownloadedSongDeletePhase.DELETING_REFERENCES,
                        totalReferenceCount = deletion.requestedReferences.size,
                        completedReferenceCount = completedReferenceCount.get(),
                        failedReferenceCount = failedReferenceCount.get()
                    )
                }
            }
        }
        deletion.deletedReferences = if (deletion.requestedReferences.isNotEmpty()) {
            if (deletesEntireCatalog) {
                ManagedDownloadStorage.deleteFullLibraryReferences(
                    context = appContext,
                    references = deletion.requestedReferences,
                    onDeleteAttemptFinished = onDeleteAttemptFinished
                )
            } else {
                ManagedDownloadStorage.deleteReferences(
                    context = appContext,
                    references = deletion.requestedReferences,
                    onDeleteAttemptFinished = onDeleteAttemptFinished
                )
            }
        } else {
            emptySet()
        }
        catalogDeletion.updateDownloadedSongDeleteProgress(
            session = session,
            phase = DownloadedSongDeletePhase.VERIFYING_REFERENCES,
            totalReferenceCount = deletion.requestedReferences.size,
            completedReferenceCount = deletion.deletedReferences.size,
            failedReferenceCount = (deletion.requestedReferences.size - deletion.deletedReferences.size)
                .coerceAtLeast(0)
        )
        deletion.snapshotComplete = deletesEntireCatalog && fullLibraryDeletePlan?.snapshotComplete == true
        verifyFullLibraryDeletion(
            appContext, session, targetSongs, deletesEntireCatalog, fullLibraryDeletePlan != null,
            deletion, onDeleteAttemptFinished
        )
        return deletion
    }

    private suspend fun buildFullLibraryDeletionPlan(
        appContext: Context,
        targetSongs: List<DownloadedSong>,
        deletesEntireCatalog: Boolean
    ): ManagedDownloadFullDeletePlan? {
        return if (deletesEntireCatalog) {
            try {
                ManagedDownloadStorage.buildFullLibraryDeletePlan(appContext, targetSongs).takeIf { plan ->
                    PersistentDownloadedSongDeleteIntentStore.mergeOwnedReferences(
                        appContext, ManagedDownloadStorage.currentSnapshotCacheKey(appContext), plan.requestedReferences
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                NPLogger.w(
                    TAG,
                    "全选删除兜底快照失败，保留恢复意图: ${error.message}",
                    error
                )
                null
            }
        } else {
            null
        }
    }

    private suspend fun resolvePhysicalDeletionResult(
        appContext: Context,
        session: DownloadedSongDeleteSession,
        targetSongs: List<DownloadedSong>,
        deletesEntireCatalog: Boolean,
        deletePlans: List<ManagedDownloadSongDeletePlan>,
        requestedReferences: Set<String>,
        deletedReferences: Set<String>,
        remainingReferences: Set<String>,
        fullLibrarySnapshotComplete: Boolean
    ): DownloadedSongDeleteResult {
        val perSongDeletionResult = if (deletesEntireCatalog) {
            DownloadedSongDeleteResult(
                deletedSongs = emptyList(),
                failedSongs = targetSongs
            )
        } else {
            resolveDownloadedSongDeleteResult(
                deletePlans = deletePlans,
                deletedReferences = deletedReferences
            )
        }
        val confirmedMissingAudioReferences = if (
            deletesEntireCatalog && (!fullLibrarySnapshotComplete || remainingReferences.isNotEmpty())
        ) {
            val deletedIndex = ManagedDownloadDeleteReferenceIndex(deletedReferences)
            findConfirmedMissingDownloadedSongs(
                appContext,
                targetSongs.filter { deletedIndex.resolve(it.deletionIdentity()) == null }
            ).mapTo(linkedSetOf(), DownloadedSong::deletionIdentity)
        } else {
            emptySet()
        }
        val deletionResult = resolveConfirmedFullLibraryDeleteResult(
            targetSongs = targetSongs,
            snapshotComplete = fullLibrarySnapshotComplete,
            requestedReferences = requestedReferences,
            deletedReferences = deletedReferences,
            remainingReferences = remainingReferences,
            fallback = perSongDeletionResult,
            confirmedMissingAudioReferences = confirmedMissingAudioReferences
        )
        if (deletionResult.failedSongs.isNotEmpty()) {
            NPLogger.w(
                TAG,
                "批量删除下载音频不完整: failed=${deletionResult.failedSongs.size}"
            )
        }

        catalogDeletion.updateDownloadedSongDeleteProgress(
            session = session,
            phase = DownloadedSongDeletePhase.FINALIZING,
            totalReferenceCount = requestedReferences.size,
            completedReferenceCount = deletedReferences.size,
            failedReferenceCount = remainingReferences.size
        )
        return deletionResult
    }

    private suspend fun removeDeleteArtifactRecords(
        appContext: Context,
        deletesEntireCatalog: Boolean,
        deletionResult: DownloadedSongDeleteResult,
        remainingReferences: Set<String>,
        fullLibrarySnapshotIncomplete: Boolean
    ): DeleteArtifactCleanup {
        // 物理引用删除后只做一次批量凭据收尾。旧实现按歌曲逐条打开
        // Room 事务和 fast index 分片，847 首歌曲会把删除屏障长时间挂住
        var artifactCleanupComplete = true
        var fastIndexCleanupComplete = true
        var artifactCleanupSummary = ""
        var fastIndexFailureCount = 0
        if (
            deletesEntireCatalog &&
                deletionResult.failedSongs.isEmpty() &&
                remainingReferences.isEmpty() &&
                !fullLibrarySnapshotIncomplete
        ) {
            val artifactResult = runCatching {
                managedDownloadArtifactCoordinator
                    .deleteAllAfterCancellationSettled(appContext)
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "全选删除批量清理 artifact 失败，保留恢复意图: " +
                        error.message,
                    error
                )
            }.getOrNull()
            artifactCleanupComplete = artifactResult?.isComplete == true
            artifactCleanupSummary = artifactResult?.let { result ->
                "requested=${result.requestedCount}, removed=${result.removedCount}, " +
                    "missing=${result.missingCount}, raced=${result.racedCount}"
            } ?: "unavailable"
            if (!artifactCleanupComplete) {
                NPLogger.w(
                    TAG,
                    "全选删除发现 artifact 租约仍在变化，保留恢复意图: " +
                        artifactCleanupSummary
                )
            }
            fastIndexCleanupComplete = runCatching {
                ManagedDownloadStorage.clearFastIndexForConfirmedEmptyLibrary(
                    appContext
                )
            }.onFailure { error ->
                NPLogger.w(
                    TAG,
                    "全选删除清空 fast index 异常，保留恢复意图: " +
                        error.message,
                    error
                )
            }.getOrDefault(false)
            if (!fastIndexCleanupComplete) {
                fastIndexFailureCount = 1
            }
        } else if (!deletesEntireCatalog && deletionResult.deletedSongs.isNotEmpty()) {
            val stableKeys = deletionResult.deletedSongs.mapNotNull { song ->
                song.remoteSourceStableKeyOrNull()
                    ?: song.stableKey?.trim()?.takeIf(String::isNotBlank)
            }.toSet()
            if (stableKeys.isNotEmpty()) {
                val artifactResult = runCatching {
                    managedDownloadArtifactCoordinator.deleteByStableKeys(
                        context = appContext,
                        stableKeys = stableKeys
                    )
                }.onFailure { error ->
                    NPLogger.w(
                        TAG,
                        "批量删除 artifact 凭据失败，交给对账重试: " +
                            error.message,
                        error
                    )
                }.getOrNull()
                artifactCleanupComplete = artifactResult?.isComplete == true
                artifactCleanupSummary = artifactResult?.let { result ->
                    "requested=${result.requestedCount}, removed=${result.removedCount}, " +
                        "missing=${result.missingCount}, raced=${result.racedCount}"
                } ?: "unavailable"
                val indexResults = runCatching {
                    ManagedDownloadStorage.removeFastIndexEntries(
                        context = appContext,
                        stableKeys = stableKeys
                    )
                }.onFailure { error ->
                    NPLogger.w(
                        TAG,
                        "批量删除 fast index 异常，交给对账重试: ${error.message}",
                        error
                    )
                }.getOrDefault(emptyList())
                fastIndexFailureCount = indexResults.count { result ->
                    result is ManagedLibraryFastIndexMutationResult.Failed
                }
                fastIndexCleanupComplete = fastIndexFailureCount == 0
            }
        }
        return DeleteArtifactCleanup(artifactCleanupComplete, fastIndexCleanupComplete, artifactCleanupSummary, fastIndexFailureCount)
    }

    private suspend fun settleCatalogAfterPhysicalDeletion(
        appContext: Context,
        session: DownloadedSongDeleteSession,
        deletesEntireCatalog: Boolean,
        deletionResult: DownloadedSongDeleteResult,
        remainingReferences: Set<String>,
        fullLibrarySnapshotIncomplete: Boolean,
        cleanup: DeleteArtifactCleanup
    ) {
        val (artifactCleanupComplete, fastIndexCleanupComplete, artifactCleanupSummary, fastIndexFailureCount) = cleanup
        // 先完成 artifact 和索引的批量收尾，再触发 catalog 持久化，
        // 避免延迟中的 catalog job 把刚删除的 Room 行重新写回来
        catalogDeletion.settleDownloadedSongDeleteSession(
            context = appContext,
            session = session,
            deletedSongs = deletionResult.deletedSongs,
            restoredSongs = deletionResult.failedSongs
        )
        if (
            deletesEntireCatalog &&
                deletionResult.failedSongs.isEmpty() &&
                remainingReferences.isEmpty() &&
                !fullLibrarySnapshotIncomplete &&
                artifactCleanupComplete &&
                fastIndexCleanupComplete
        ) {
            // settle 阶段只合并 catalog 写入，先确认新 catalog 已落盘
            // 再清理删除意图，避免进程在两者之间死亡后恢复出白色歌曲
            catalogPublication.cancelScheduledDownloadedSongsCatalogPersist()
            val catalogPersisted = catalogPersistence.mutex.withLock {
                catalogScan.persistConfirmedEmptyDownloadedSongsCatalog(appContext)
            }
            val deleteIntentCleared = catalogPersisted &&
                PersistentDownloadedSongDeleteIntentStore.clear(appContext)
            if (catalogPersisted && !deleteIntentCleared) {
                NPLogger.w(
                    TAG,
                    "全选删除已完成但恢复意图未清理，后续启动将进行幂等复查"
                )
            } else if (!catalogPersisted) {
                NPLogger.w(
                    TAG,
                    "全选删除 catalog 未确认落盘，保留恢复意图等待重试"
                )
            } else {
                // 文件和 catalog 都已经确认删除。清掉任务清空的残留展示状态，
                // 不要求重启应用才能退出阶段 4/4。
                clearPersistedDownloadClearProgress(appContext)
                clearFence.finishReleasedTaskClearState(appContext)
            }
        } else if (deletesEntireCatalog && fullLibrarySnapshotIncomplete) {
            NPLogger.w(
                TAG,
                "全选删除兜底快照不完整，保留恢复意图等待完整复查"
            )
        } else if (
            deletesEntireCatalog &&
                (!artifactCleanupComplete || !fastIndexCleanupComplete)
        ) {
            NPLogger.w(
                TAG,
                "全选删除凭据收尾未完成，保留恢复意图: " +
                    "artifact=$artifactCleanupSummary, " +
                    "fastIndexComplete=$fastIndexCleanupComplete"
            )
        }
        if (deletesEntireCatalog &&
            PersistentDownloadedSongDeleteIntentStore.hasPending(appContext) &&
            (deletionResult.failedSongs.isNotEmpty() || remainingReferences.isNotEmpty() ||
                fullLibrarySnapshotIncomplete || !artifactCleanupComplete || !fastIndexCleanupComplete)
        ) {
            if (clearRecovery.finishUnconfirmedFullLibraryDelete(appContext)) {
                NPLogger.w(TAG, "全选删除仍有未确认文件，已归档引用并释放下载栅栏")
            }
        }
        if (
            !artifactCleanupComplete ||
                fastIndexFailureCount > 0
        ) {
            NPLogger.w(
                TAG,
                "批量删除凭据对账待复查: artifact=$artifactCleanupSummary, " +
                    "fastIndexFailed=$fastIndexFailureCount"
            )
        }
        catalogPublication.scheduleCatalogReconcile(
            appContext,
            forceRefresh = deletionResult.failedSongs.isNotEmpty() ||
                remainingReferences.isNotEmpty() ||
                fullLibrarySnapshotIncomplete ||
                fastIndexFailureCount > 0
        )
    }

    private fun reportPhysicalDeleteResult(
        appContext: Context,
        session: DownloadedSongDeleteSession,
        startedAtMs: Long,
        targetSongs: List<DownloadedSong>,
        deletesEntireCatalog: Boolean,
        deletionResult: DownloadedSongDeleteResult,
        remainingReferences: Set<String>,
        fullLibrarySnapshotIncomplete: Boolean,
        deletion: DeletedReferences,
        cleanup: DeleteArtifactCleanup,
        fullLibraryDeletePlan: ManagedDownloadFullDeletePlan?
    ): DownloadedSongDeleteResult {
        val cleanupPending = deletesEntireCatalog &&
            PersistentDownloadedSongDeleteIntentStore.hasPending(appContext)
        val elapsedMs = SystemClock.elapsedRealtime() - startedAtMs
        NPLogger.i(
            TAG,
            "批量删除下载结束: songs=${targetSongs.size}, requested=${deletion.requestedReferences.size}, " +
                "deleted=${deletion.deletedReferences.size}, failed=${deletionResult.failedSongs.size}, " +
                "physicalCleanupPending=$cleanupPending, elapsedMs=$elapsedMs, " +
                "targetMs=5000, overBudget=${elapsedMs > 5_000L}"
        )
        catalogDeletion.updateDownloadedSongDeleteProgress(
            session = session,
            phase = if (deletionResult.failedSongs.isEmpty() &&
                remainingReferences.isEmpty() && !fullLibrarySnapshotIncomplete &&
                cleanup.artifactCleanupComplete && cleanup.fastIndexCleanupComplete && !cleanupPending
            ) {
                DownloadedSongDeletePhase.COMPLETED
            } else {
                DownloadedSongDeletePhase.FAILED
            },
            totalReferenceCount = deletion.requestedReferences.size,
            completedReferenceCount = deletion.deletedReferences.size,
            failedReferenceCount = maxOf(
                remainingReferences.size,
                fullLibraryDeletePlan?.unresolvedPendingReferences?.size ?: 0
            )
        )
        return deletionResult.copy(physicalCleanupPending = cleanupPending)
    }
}

internal interface DownloadCatalogDeleteFilesPort {
    fun requestDownloadTaskCancellation(songKeys: Collection<String>): Job?
}
