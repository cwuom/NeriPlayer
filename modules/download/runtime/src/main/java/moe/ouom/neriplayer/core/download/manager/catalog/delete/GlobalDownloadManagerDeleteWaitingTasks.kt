package moe.ouom.neriplayer.core.download.manager.catalog.delete

import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskPresentationUpdates
import android.content.Context
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchIdentity
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.core.download.execution.worker.DownloadStorageRecoveryWorker
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchPresentation
import moe.ouom.neriplayer.core.download.manager.batch.cancellation.DownloadCancellationRecovery
import moe.ouom.neriplayer.core.download.manager.runtime.DownloadScheduling
import moe.ouom.neriplayer.core.download.manager.state.DownloadBatchPresentationRegistry
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.policy.nextDownloadOperationCreatedAtMs
import moe.ouom.neriplayer.core.download.quality.changeReusedDownloadQuality
import moe.ouom.neriplayer.core.download.storage.queue.DownloadRecoveryRoomStore
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.core.player.download.network.DownloadNetworkRecoveryMonitor
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.settings.download.resolveDownloadAudioQualitySelection
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

internal class DownloadDeleteWaitingTasks(
    private val scope: CoroutineScope,
    private val admission: DownloadAdmission,
    private val audioNetworkRecovery: DownloadNetworkRecoveryMonitor,
    private val batchPresentation: DownloadBatchPresentation,
    private val batchPresentations: DownloadBatchPresentationRegistry,
    private val cancellationRecovery: DownloadCancellationRecovery,
    private val catalogDeletion: DownloadCatalogDeletion,
    private val downloadCancellation: DownloadCancellationState,
    private val scheduling: DownloadScheduling,
    private val taskStore: DownloadTaskStore,
    private val taskPresentationUpdates: DownloadTaskPresentationUpdates
) {
    internal suspend fun deferDownloadForDeleteCleanup(
        context: Context,
        songs: Collection<SongItem>,
        userInitiated: Boolean,
        admissionTicket: Long?,
        batchPresentationId: Long? = null,
        requiresWifiNetworkOverride: Boolean? = null,
        chosenAudioQuality: DownloadAudioQualitySelection? = null
    ): Boolean {
        val ticket = admissionTicket ?: return false
        var deferred = false
        val admitted = admission.admitDownloadMutationForStableKeys(
            context, ticket, songs.map(SongItem::stableKey)
        ) {
            deferred = persistDownloadWaitingForDeleteCleanup(
                context, songs, userInitiated, ticket, batchPresentationId, requiresWifiNetworkOverride, chosenAudioQuality
            )
        }
        return admitted && deferred
    }

    private suspend fun persistDownloadWaitingForDeleteCleanup(
        context: Context,
        songs: Collection<SongItem>,
        userInitiated: Boolean,
        admissionTicket: Long,
        batchPresentationId: Long?,
        requiresWifiNetworkOverride: Boolean?,
        chosenAudioQuality: DownloadAudioQualitySelection?
    ): Boolean {
        val appContext = context.applicationContext
        val distinctSongs = songs.distinctBy(SongItem::stableKey)
        val songKeys = distinctSongs.map(SongItem::stableKey)
        if (
            distinctSongs.isEmpty() ||
                !admission.isDownloadAdmissionTicketCurrentForStableKeys(
                    context = appContext,
                    admissionTicket = admissionTicket,
                    stableKeys = songKeys
                )
        ) {
            return false
        }
        if (!prepareDeleteWaitingAdmission(appContext, distinctSongs, songKeys, userInitiated, admissionTicket)) return false
        val currentNetworkType = appContext.currentDownloadNetworkTypeOrNull()
        val requiresWifiNetwork = requiresWifiNetworkOverride ?: (
            !userInitiated || currentNetworkType == null || currentNetworkType == TrafficNetworkType.WIFI
            )
        val operationCreatedAtMs = nextDownloadOperationCreatedAtMs(
            requestedAtMs = System.currentTimeMillis(),
            cancellationCutoffs = songKeys.mapNotNull { songKey ->
                downloadCancellation.snapshotCutoff(songKey)
            }
        )
        var batchIdentity: DownloadBatchIdentity? = null
        val operationIds = try {
            val excludedOperationIds = distinctSongs
                .flatMap { song -> downloadCancellation.operationIdsOrEmpty(song.stableKey()) }
                .toSet()
            val forceNewOperationForStableKeys = distinctSongs
                .map(SongItem::stableKey)
                .filter(downloadCancellation::requiresForceNew)
                .toSet()
            val quality = chosenAudioQuality ?: resolveDownloadAudioQualitySelection(appContext)
            val database = NeriUserDataDatabase.getInstance(appContext)
            database.withTransaction {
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
                        downloadAudioQuality = quality,
                        excludedOperationIds = excludedOperationIds,
                        forceNewOperationForStableKeys = forceNewOperationForStableKeys
                    )
                if (batchPresentationId != null && waiting.operationIds.isNotEmpty()) {
                    val requests = waiting.requestsByOperationId.values.toList()
                    val identity = DownloadExecutionRoomStore.createBatchSnapshot(
                        context = appContext,
                        songs = requests.map { it.song },
                        clearEpoch = PersistentDownloadClearFenceStore.currentEpoch(appContext),
                        networkGeneration = audioNetworkRecovery.currentDownloadNetworkGeneration(),
                        database = database
                    )
                    DownloadExecutionRoomStore.attachBatchIdentity(
                        appContext, identity, requests, database = database
                    )
                    batchIdentity = identity
                }
                waiting.operationIds
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "删除清理等待意图未能落盘: songs=${distinctSongs.size}, " +
                    "error=${error.message}",
                error
            )
            return false
        }
        if (operationIds.isEmpty()) {
            return false
        }
        // 卡片恢复失败也不能丢失已经落盘的唤醒
        DownloadStorageRecoveryWorker.schedule(appContext)
        if (!admission.isDownloadAdmissionTicketCurrentForStableKeys(
                context = appContext,
                admissionTicket = admissionTicket,
                stableKeys = songKeys
            )
        ) {
            return false
        }
        if (!restoreDeleteWaitingTaskCards(
                appContext, operationIds, batchPresentationId, batchIdentity, distinctSongs.size
            )) return false
        NPLogger.w(
            TAG,
            "旧下载文件清理未收敛，保留等待重试意图: " +
                "songs=${distinctSongs.size}, operations=${operationIds.size}"
        )
        return true
    }

    private suspend fun prepareDeleteWaitingAdmission(
        appContext: Context,
        distinctSongs: List<SongItem>,
        songKeys: List<String>,
        userInitiated: Boolean,
        admissionTicket: Long
    ): Boolean {
        if (userInitiated) {
            if (!cancellationRecovery.clearSongCancellationForFreshStart(
                context = appContext,
                songKeys = distinctSongs.map(SongItem::stableKey)
            )) {
                NPLogger.w(
                    TAG,
                    "删除清理等待意图暂缓，旧取消 operation 快照尚未完成: " +
                        "songs=${distinctSongs.size}"
                )
                return false
            }
        }
        if (!admission.isDownloadAdmissionTicketCurrentForStableKeys(
                context = appContext,
                admissionTicket = admissionTicket,
                stableKeys = songKeys
            )
        ) {
            return false
        }
        return true
    }

    private suspend fun restoreDeleteWaitingTaskCards(
        appContext: Context,
        operationIds: List<String>,
        batchPresentationId: Long?,
        batchIdentity: DownloadBatchIdentity?,
        songCount: Int
    ): Boolean {
        try {
            val database = NeriUserDataDatabase.getInstance(appContext)
            database.withTransaction {
                val snapshots = DownloadExecutionRoomStore.readOperationSnapshots(
                    context = appContext,
                    operationIds = operationIds,
                    database = database
                ).filterValues { it.state == WAITING_STORAGE_MUTATION_OPERATION_STATE }
                if (snapshots.isEmpty()) return@withTransaction
                val durableAttemptIds = snapshots.values.mapNotNull { snapshot ->
                    snapshot.request.attemptId
                        ?.takeIf { attemptId -> attemptId > 0L }
                        ?.let { attemptId ->
                            snapshot.request.song.stableKey() to attemptId
                        }
                }.toMap()
                val attempts = taskStore.ensureDownloadTasks(
                    songs = snapshots.values.map { it.request.song },
                    status = DownloadStatus.WAITING_NETWORK,
                    durableAttemptIds = durableAttemptIds
                )
                if (batchPresentationId != null) {
                    batchIdentity?.let { identity ->
                        batchPresentations.bindDurableIdentity(batchPresentationId, identity)
                        batchPresentation.beginBatchDownloadPresentation(
                            songs = snapshots.values.map { it.request.song },
                            batchId = batchPresentationId
                        )
                        batchPresentation.bindBatchDownloadPresentationAttempts(
                            batchId = batchPresentationId,
                            attemptIdsBySongKey = attempts,
                            operationIdsBySongKey = snapshots.values.associate {
                                it.request.song.stableKey() to it.request.operationId
                            }
                        )
                    }
                }
                attempts.forEach { (songKey, attemptId) ->
                    taskStore.updateTaskStatus(
                        songKey = songKey,
                        status = DownloadStatus.WAITING_NETWORK,
                        expectedAttemptId = attemptId
                    )
                }
                snapshots.values.forEach { snapshot ->
                    val request = snapshot.request
                    val attemptId = attempts[request.song.stableKey()] ?: return@forEach
                    taskPresentationUpdates.publishDownloadStage(
                        song = request.song,
                        stage = DownloadStage.WAITING_DELETE_CLEANUP,
                        operationId = request.operationId,
                        attemptId = attemptId
                    )
                    if (request.attemptId == attemptId) return@forEach
                    DownloadExecutionRoomStore.ensureAttemptId(
                        context = appContext,
                        operationId = request.operationId,
                        stableKey = request.song.stableKey(),
                        attemptId = attemptId,
                        database = database
                    )
                }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "删除清理等待任务卡片未能恢复: songs=$songCount, " +
                    "error=${error.message}",
                error
            )
            return false
        }
        return true
    }

    internal suspend fun markDownloadWaitingForDeleteCleanup(
        context: Context,
        songKey: String,
        operationId: String,
        expectedAttemptId: Long? = null,
        admissionTicket: Long? = null
    ) {
        if (
            admissionTicket != null &&
                !admission.isDownloadAdmissionTicketCurrent(
                    context = context,
                    admissionTicket = admissionTicket,
                    stableKey = songKey,
                    operationId = operationId
                )
        ) {
            return
        }
        val task = taskStore.findTask(songKey)
        val attemptId = expectedAttemptId ?: task?.attemptId
        if (attemptId != null) {
            taskStore.updateTaskStatus(
                songKey = songKey,
                status = DownloadStatus.WAITING_NETWORK,
                expectedAttemptId = attemptId
            )
        }
        val request = try {
            DownloadExecutionRoomStore.read(context.applicationContext, operationId)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "读取删除清理等待 operation 失败: operationId=$operationId, " +
                    "error=${error.message}",
                error
            )
            null
        }
        if (request == null || request.song.stableKey() != songKey) {
            NPLogger.w(
                TAG,
                "删除清理等待 operation 与歌曲不匹配，跳过状态变更: " +
                    "songKey=$songKey, operationId=$operationId"
            )
            return
        }
        taskPresentationUpdates.publishDownloadStage(
            song = request.song,
            stage = DownloadStage.WAITING_DELETE_CLEANUP,
            operationId = operationId,
            attemptId = attemptId
        )
        val markedRetryable = try {
            DownloadExecutionRoomStore.markWaitingForStorageMutation(
                context = context.applicationContext,
                operationId = operationId,
                errorCode = "WAITING_DELETE_CLEANUP"
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            NPLogger.w(
                TAG,
                "写入删除清理等待状态失败: operationId=$operationId, " +
                    "error=${error.message}",
                error
            )
            false
        }
        NPLogger.w(
            TAG,
            "旧下载文件清理未收敛，任务进入等待清理重试: " +
                "songKey=$songKey, operationId=$operationId, marked=$markedRetryable"
        )
        if (markedRetryable) DownloadStorageRecoveryWorker.schedule(context.applicationContext)
    }

    internal fun scheduleDeleteCleanupRetry(
        context: Context,
        songKeys: Collection<String>,
        admissionTicket: Long?
    ) {
        val keys = songKeys.filter(String::isNotBlank).toSet()
        if (keys.isEmpty()) return
        val appContext = context.applicationContext
        DownloadStorageRecoveryWorker.schedule(appContext)
        scope.launch {
            if (!catalogDeletion.awaitDownloadedSongDeletion(keys)) {
                NPLogger.w(
                    TAG,
                    "删除清理重试仍在等待，保留持久等待意图: keys=${keys.size}"
                )
                return@launch
            }
            val ticket = admissionTicket?.takeIf {
                admission.isDownloadAdmissionTicketCurrentForStableKeys(
                    context = appContext,
                    admissionTicket = it,
                    stableKeys = keys
                )
            } ?: return@launch
            val promoted = admission.promoteWaitingStorageMutationsForRecovery(
                context = appContext,
                admissionTicket = ticket
            )
            if (promoted > 0) {
                scheduling.wakeDownloadExecutionPump(appContext, reason = "delete_cleanup_released")
            }
        }
    }
}
