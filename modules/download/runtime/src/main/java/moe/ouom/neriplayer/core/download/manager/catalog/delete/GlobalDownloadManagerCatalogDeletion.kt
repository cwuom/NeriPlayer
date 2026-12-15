package moe.ouom.neriplayer.core.download.manager.catalog.delete

import android.content.Context
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.DownloadedSongDeleteSession
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.catalog.PersistentDownloadedSongDeleteIntentStore
import moe.ouom.neriplayer.core.download.cleanup.DownloadedSongDeleteVisibility
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.manager.admission.DOWNLOADED_SONG_DELETE_BARRIER_POLL_MS
import moe.ouom.neriplayer.core.download.manager.batch.DownloadClearRecovery
import moe.ouom.neriplayer.core.download.manager.catalog.DownloadCatalogPublication
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongCatalogState
import moe.ouom.neriplayer.core.download.manager.state.DownloadedSongDeleteState
import moe.ouom.neriplayer.core.download.policy.mergeDownloadedSongsAfterDelete
import moe.ouom.neriplayer.core.download.policy.remoteSourceStableKeyOrNull
import moe.ouom.neriplayer.core.download.policy.shouldDeleteEntireDownloadedLibrary
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeletePhase
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeleteProgress
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeleteResult
import moe.ouom.neriplayer.data.model.download.execution.DownloadClearPurpose

/** 删除屏障只允许短暂等待，超时由持久恢复流程重试 */
internal const val DOWNLOADED_SONG_DELETE_BARRIER_TIMEOUT_MS = 1_500L

internal fun downloadedSongDeletionKeys(songs: Collection<DownloadedSong>): Set<String> {
    return songs.mapNotNullTo(linkedSetOf()) { song ->
        song.remoteSourceStableKeyOrNull()
            ?: song.stableKey?.trim()?.takeIf(String::isNotBlank)
    }
}

internal fun selectDeletionCancellationKeys(
    requestedKeys: Set<String>,
    taskStatuses: Map<String, DownloadStatus>,
    durableKeys: Set<String>,
    activeKeys: Set<String>
): Set<String> {
    return requestedKeys.filterTo(linkedSetOf()) { songKey ->
        songKey in durableKeys || songKey in activeKeys ||
            taskStatuses[songKey] == DownloadStatus.QUEUED ||
            taskStatuses[songKey] == DownloadStatus.DOWNLOADING ||
            taskStatuses[songKey] == DownloadStatus.WAITING_NETWORK
    }
}

internal class DownloadCatalogDeletion(
    private val scope: CoroutineScope,
    private val catalogPublication: DownloadCatalogPublication,
    private val clearRecovery: DownloadClearRecovery,
    private val downloadAdmissionGate: DownloadAdmissionGate,
    private val downloadedSongCatalog: DownloadedSongCatalogState,
    private val downloadedSongDeletes: DownloadedSongDeleteState,
    private val scheduling: DownloadScheduling,
    private val port: DownloadCatalogDeletionPort
) {
    internal fun scheduleFullLibraryDeleteRecoveryIfNeeded(
        context: Context,
        session: DownloadedSongDeleteSession
    ) {
        if (!session.fullLibraryDelete || !session.deleteIntentDurable) {
            return
        }
        // 不在删除入口同步读取磁盘状态。恢复协程会在启动后再次确认意图和
        // fence，成功删除已经清理意图时会直接退出
        clearRecovery.scheduleDeferredFullLibraryDeleteRecovery(context)
    }

    internal fun restoreDeferredDownloadedSongDeleteSession(
        context: Context,
        session: DownloadedSongDeleteSession
    ): DownloadedSongDeleteResult {
        updateDownloadedSongDeleteProgress(
            session = session,
            phase = DownloadedSongDeletePhase.WAITING_FOR_DIRECTORY
        )
        settleDownloadedSongDeleteSession(
            context = context,
            session = session,
            deletedSongs = emptyList(),
            restoredSongs = session.targetSongs
        )
        catalogPublication.scheduleCatalogReconcile(context, forceRefresh = true)
        return DownloadedSongDeleteResult(
            deletedSongs = emptyList(),
            failedSongs = session.targetSongs,
            physicalCleanupPending = session.fullLibraryDelete && session.deleteIntentDurable
        )
    }

    internal fun beginDownloadedSongDeleteSession(
        context: Context,
        targetSongs: List<DownloadedSong>,
        deleteEntireLibrary: Boolean = false
    ): DownloadedSongDeleteSession {
        val deletionKeys = downloadedSongDeletionKeys(targetSongs)
        beginDownloadedSongDeletion(deletionKeys)
        var visibilityToken: DownloadedSongDeleteVisibility.Token? = null
        var deleteIntentDurable = true
        return try {
            synchronized(downloadedSongCatalog.mutationLock) {
                val previousSongs = downloadedSongCatalog.songs.value
                val currentVisibilityToken = downloadedSongDeletes.visibility.begin(targetSongs)
                visibilityToken = currentVisibilityToken
                val currentRootKey = ManagedDownloadStorage.currentSnapshotCacheKey(context)
                val pendingIntentExists =
                    PersistentDownloadedSongDeleteIntentStore.hasPending(context)
                val persistedIntent = PersistentDownloadedSongDeleteIntentStore.read(context)
                if (
                    pendingIntentExists &&
                        (persistedIntent == null || persistedIntent.rootKey != currentRootKey)
                ) {
                    NPLogger.e(
                        TAG,
                        "检测到无法确认归属的全选删除意图，拒绝覆盖并保留原文件: " +
                            "currentRoot=$currentRootKey"
                    )
                    throw IllegalStateException(
                        "existing full-library delete intent is unreadable or belongs to another root"
                    )
                }
                // 部分提交后的回放可能只剩少量 catalog 行，持久意图仍拥有整批清空栅栏
                val deletesEntireCatalog = shouldDeleteEntireDownloadedLibrary(
                    explicitlyRequested = deleteEntireLibrary,
                    pendingDeleteIntentExists = persistedIntent != null
                )
                if (deletesEntireCatalog) {
                    if (persistedIntent == null) {
                        val intentPersisted = PersistentDownloadedSongDeleteIntentStore.begin(
                            context = context,
                            rootKey = currentRootKey,
                            songs = targetSongs
                        )
                        deleteIntentDurable = intentPersisted
                        if (!intentPersisted) {
                            // 内存清空仍可继续，但保留高可见日志，便于诊断极端
                            // 的 filesDir 不可写窗口；物理删除结果仍按引用确认
                            NPLogger.e(TAG, "全选删除恢复意图未落盘，继续执行并等待目录对账")
                        }
                    }
                }
                val visibleSongs = downloadedSongDeletes.visibility.filterVisible(previousSongs)
                if (visibleSongs != previousSongs) {
                    catalogPublication.publishDownloadedSongs(context, visibleSongs, persistCatalog = false)
                }
                val clearJob = if (
                    deletesEntireCatalog && deleteIntentDurable
                ) {
                    NPLogger.d(
                        TAG,
                        "全选删除已被接受，立即建立下载清空栅栏: songs=${targetSongs.size}"
                    )
                    port.requestAllDownloadTaskCancellation(
                        purpose = DownloadClearPurpose.FULL_LIBRARY_DELETE
                    )
                } else {
                    null
                }
                DownloadedSongDeleteSession(
                    deleteId = downloadedSongDeletes.nextDeleteId(),
                    targetSongs = targetSongs,
                    previousSongs = previousSongs,
                    deletionKeys = deletionKeys,
                    visibilityToken = currentVisibilityToken,
                    clearJob = clearJob,
                    fullLibraryDelete = deletesEntireCatalog,
                    deleteIntentDurable = deleteIntentDurable
                ).also { session ->
                    downloadedSongDeletes.publishProgress(
                        DownloadedSongDeleteProgress(
                            deleteId = session.deleteId,
                            phase = DownloadedSongDeletePhase.PREPARING,
                            requestedSongCount = targetSongs.size,
                            fullLibraryDelete = deletesEntireCatalog
                        )
                    )
                }
            }
        } catch (error: Throwable) {
            visibilityToken?.let(downloadedSongDeletes.visibility::finish)
            endDownloadedSongDeletion(deletionKeys)
            throw error
        }
    }

    internal fun beginDownloadedSongDeletion(songKeys: Collection<String>) {
        songKeys.forEach { songKey ->
            downloadedSongDeletes.beginDeletion(songKey)
        }
    }

    internal fun endDownloadedSongDeletion(
        songKeys: Collection<String>,
        context: Context? = null
    ) {
        songKeys.forEach { songKey ->
            downloadedSongDeletes.endDeletion(songKey)
        }
        if (context != null) {
            port.scheduleDeleteCleanupRetry(context, songKeys, downloadAdmissionGate.openTicketOrNull())
            if (!downloadedSongDeletes.hasDeletions() &&
                !PersistentDownloadClearFenceStore.isActive(context)
            ) {
                scheduling.wakeDownloadExecutionPump(context, "download_deletion_settled")
            }
        }
    }

    internal suspend fun awaitDownloadedSongDeletion(
        songKeys: Collection<String>
    ): Boolean {
        val keys = songKeys.filter(String::isNotBlank).toSet()
        if (keys.isEmpty()) {
            return true
        }
        val settled = withTimeoutOrNull(DOWNLOADED_SONG_DELETE_BARRIER_TIMEOUT_MS.milliseconds) {
            while (keys.any(downloadedSongDeletes::isDeleting)) {
                delay(DOWNLOADED_SONG_DELETE_BARRIER_POLL_MS.milliseconds)
            }
            true
        } == true
        if (!settled) {
            NPLogger.w(
                TAG,
                "等待旧下载文件清理超时，交由后台重试: " +
                    "keys=${keys.size}, " +
                    "timeoutMs=$DOWNLOADED_SONG_DELETE_BARRIER_TIMEOUT_MS"
            )
        }
        return settled
    }

    internal suspend fun awaitAllDownloadedSongDeletions(): Boolean {
        if (!isDownloadedSongDeletionActive()) {
            return true
        }
        val settled = withTimeoutOrNull(DOWNLOADED_SONG_DELETE_BARRIER_TIMEOUT_MS.milliseconds) {
            while (isDownloadedSongDeletionActive()) {
                delay(DOWNLOADED_SONG_DELETE_BARRIER_POLL_MS.milliseconds)
            }
            true
        } == true
        if (!settled) {
            NPLogger.w(
                TAG,
                "等待下载删除集合清理超时，跳过本轮目录扫描: " +
                    "timeoutMs=$DOWNLOADED_SONG_DELETE_BARRIER_TIMEOUT_MS"
            )
        }
        return settled
    }

    internal fun isDownloadedSongDeletionActive(): Boolean {
        return downloadedSongDeletes.hasDeletions() ||
            downloadedSongDeletes.visibility.hasActiveDeletions()
    }

    internal fun settleDownloadedSongDeleteSession(
        context: Context,
        session: DownloadedSongDeleteSession,
        deletedSongs: List<DownloadedSong>,
        restoredSongs: List<DownloadedSong>
    ): List<DownloadedSong> {
        var shouldPersistCatalog = false
        val settledSongs = synchronized(downloadedSongCatalog.mutationLock) {
            downloadedSongDeletes.visibility.recordDeleted(
                token = session.visibilityToken,
                songs = deletedSongs
            )
            val ownedDeletedSongs = deletedSongs.filter { song ->
                downloadedSongDeletes.visibility.owns(session.visibilityToken, song)
            }
            val ownedRestoredSongs = restoredSongs.filter { song ->
                downloadedSongDeletes.visibility.owns(session.visibilityToken, song) &&
                    !downloadedSongDeletes.visibility.wasPhysicallyDeleted(
                        session.visibilityToken,
                        song
                    )
            }
            val currentSongs = downloadedSongCatalog.songs.value
            val restorationSourceSongs = (
                session.previousSongs +
                    session.visibilityToken.baselineSongsByIdentity.values
                ).distinctBy { song -> song.deletionIdentity().trim() }
            val mergedSongs = mergeDownloadedSongsAfterDelete(
                currentSongs = currentSongs,
                previousSongs = restorationSourceSongs,
                deletedSongs = ownedDeletedSongs,
                restoredSongs = ownedRestoredSongs
            )
            shouldPersistCatalog = ownedDeletedSongs.isNotEmpty() ||
                ownedRestoredSongs.isNotEmpty() ||
                deletedSongs.any { song ->
                    downloadedSongDeletes.visibility.wasPhysicallyDeleted(
                        session.visibilityToken,
                        song
                    )
                }
            downloadedSongDeletes.visibility.finish(session.visibilityToken)
            if (mergedSongs != currentSongs) {
                catalogPublication.publishDownloadedSongs(context, mergedSongs, persistCatalog = false)
            }
            mergedSongs
        }
        if (shouldPersistCatalog) {
            catalogPublication.scheduleDownloadedSongsCatalogPersist(context)
        }
        return settledSongs
    }

    internal fun updateDownloadedSongDeleteProgress(
        session: DownloadedSongDeleteSession,
        phase: DownloadedSongDeletePhase,
        totalReferenceCount: Int? = null,
        completedReferenceCount: Int? = null,
        failedReferenceCount: Int? = null
    ) {
        downloadedSongDeletes.updateProgress { current ->
            if (current?.deleteId != session.deleteId) {
                current
            } else {
                current.copy(
                    phase = phase,
                    totalReferenceCount = totalReferenceCount
                        ?: current.totalReferenceCount,
                    completedReferenceCount = completedReferenceCount
                        ?: current.completedReferenceCount,
                    failedReferenceCount = failedReferenceCount
                        ?: current.failedReferenceCount
                )
            }
        }
    }

    internal fun deleteDownloadedSongsImpl(context: Context, songs: List<DownloadedSong>) {
        val appContext = context.applicationContext
        val targetSongs = songs.distinctBy(DownloadedSong::deletionIdentity)
        if (targetSongs.isEmpty()) {
            return
        }
        val session = try {
            beginDownloadedSongDeleteSession(appContext, targetSongs)
        } catch (error: Exception) {
            NPLogger.e(TAG, "建立下载删除会话失败: ${error.message}", error)
            catalogPublication.scheduleCatalogReconcile(appContext, forceRefresh = true)
            return
        }
        scope.launch {
            var deleteLease: AutoCloseable? = null
            try {
                deleteLease = ManagedDownloadDirectoryMutationFence.acquireDeleteLeaseOrNull(
                    appContext
                )
                if (deleteLease == null) {
                    restoreDeferredDownloadedSongDeleteSession(appContext, session)
                    NPLogger.w(
                        TAG,
                        "目录迁移进行中，删除下载稍后重试: songs=${targetSongs.size}"
                    )
                    return@launch
                }
                withContext(Dispatchers.IO) {
                    downloadedSongDeletes.mutex.withLock {
                        port.deleteDownloadedSongsOnIo(appContext, session)
                    }
                }
            } finally {
                deleteLease?.close()
                scheduleFullLibraryDeleteRecoveryIfNeeded(
                    context = appContext,
                    session = session
                )
                endDownloadedSongDeletion(session.deletionKeys, appContext)
            }
        }
    }

    internal suspend fun deleteDownloadedSongsWithResultImpl(
        context: Context,
        songs: List<DownloadedSong>,
        deleteEntireLibrary: Boolean = false
    ): DownloadedSongDeleteResult {
        val appContext = context.applicationContext
        val targetSongs = songs.distinctBy(DownloadedSong::deletionIdentity)
        if (targetSongs.isEmpty()) {
            return DownloadedSongDeleteResult.empty()
        }
        port.resetDownloadedSongDeleteFailureDismissal(appContext)
        val session = try {
            beginDownloadedSongDeleteSession(
                context = appContext,
                targetSongs = targetSongs,
                deleteEntireLibrary = deleteEntireLibrary
            )
        } catch (error: Exception) {
            downloadedSongDeletes.publishProgress(
                DownloadedSongDeleteProgress(
                    deleteId = downloadedSongDeletes.nextDeleteId(),
                    phase = DownloadedSongDeletePhase.FAILED,
                    requestedSongCount = targetSongs.size,
                    failedReferenceCount = targetSongs.size,
                    fullLibraryDelete = deleteEntireLibrary
                )
            )
            NPLogger.e(TAG, "建立下载删除会话失败: ${error.message}", error)
            catalogPublication.scheduleCatalogReconcile(appContext, forceRefresh = true)
            return DownloadedSongDeleteResult(
                deletedSongs = emptyList(),
                failedSongs = targetSongs
            )
        }
        // 页面离开后由应用作用域继续清理，调用方只接收真实物理删除结果
        return scope.async {
            try {
                withContext(Dispatchers.IO) {
                    val deleteLease = ManagedDownloadDirectoryMutationFence.acquireDeleteLeaseOrNull(
                        appContext
                    ) ?: return@withContext restoreDeferredDownloadedSongDeleteSession(
                        appContext,
                        session
                    ).also {
                        NPLogger.w(
                            TAG,
                            "目录迁移进行中，删除下载稍后重试: songs=${targetSongs.size}"
                        )
                    }
                    try {
                        downloadedSongDeletes.mutex.withLock {
                            port.deleteDownloadedSongsOnIo(appContext, session)
                        }
                    } finally {
                        deleteLease.close()
                    }
                }
            } finally {
                scheduleFullLibraryDeleteRecoveryIfNeeded(
                    context = appContext,
                    session = session
                )
                endDownloadedSongDeletion(session.deletionKeys, appContext)
            }
        }.await()
    }
}

internal interface DownloadCatalogDeletionPort {
    fun requestAllDownloadTaskCancellation(
        purpose: DownloadClearPurpose = DownloadClearPurpose.TASK_PROGRESS,
        forceConvergence: Boolean = false
    ): Job

    fun scheduleDeleteCleanupRetry(
        context: Context,
        songKeys: Collection<String>,
        admissionTicket: Long?
    )

    suspend fun deleteDownloadedSongsOnIo(
        appContext: Context,
        session: DownloadedSongDeleteSession
    ): DownloadedSongDeleteResult

    fun resetDownloadedSongDeleteFailureDismissal(context: Context)
}
