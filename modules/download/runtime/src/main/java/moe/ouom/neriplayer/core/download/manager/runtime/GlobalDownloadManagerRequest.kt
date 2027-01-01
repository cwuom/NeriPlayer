package moe.ouom.neriplayer.core.download.manager.runtime

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.TrafficRiskDownloadRequest
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.IN_FLIGHT_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.REUSABLE_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.core.download.manager.admission.DownloadAdmission
import moe.ouom.neriplayer.core.download.manager.batch.recovery.DownloadBatchHostScheduling
import moe.ouom.neriplayer.core.download.manager.batch.DownloadBatchStartup
import moe.ouom.neriplayer.core.download.manager.batch.cancellation.DownloadCancellationRecovery
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadCatalogDeletion
import moe.ouom.neriplayer.core.download.manager.catalog.delete.DownloadDeleteWaitingTasks
import moe.ouom.neriplayer.core.download.manager.facade.DownloadTaskPresentationUpdates
import moe.ouom.neriplayer.core.download.manager.state.DownloadCancellationState
import moe.ouom.neriplayer.core.download.policy.commit.requiresDownloadFinalizationRecovery
import moe.ouom.neriplayer.core.download.presentation.BatchOperationScheduleAction
import moe.ouom.neriplayer.core.download.presentation.resolveBatchOperationScheduleAction
import moe.ouom.neriplayer.core.download.quality.DownloadQualityChoice
import moe.ouom.neriplayer.core.download.quality.DownloadQualityQuestions
import moe.ouom.neriplayer.core.download.quality.DownloadQualityRequest
import moe.ouom.neriplayer.core.download.quality.chosen
import moe.ouom.neriplayer.core.download.task.DownloadTaskStore
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadExecutionSchedule
import moe.ouom.neriplayer.data.model.download.DownloadStage
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.execution.METADATA_ACTION_REQUIRED_OPERATION_STATE
import moe.ouom.neriplayer.data.model.server.isServerRadio
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

private class UserDownloadAdmissionState(val chosenAudioQuality: DownloadAudioQualitySelection?) {
    var inFlightRequestToRecover: DownloadExecutionRequest? = null
    var inFlightStateToRecover: String? = null
    var operationPersisted = false
    var requiresWifiNetwork = true
}

internal class DownloadUserRequests(
    private val admission: DownloadAdmission,
    private val cancellationRecovery: DownloadCancellationRecovery,
    private val catalogDeletion: DownloadCatalogDeletion,
    private val deleteWaitingTasks: DownloadDeleteWaitingTasks,
    private val downloadCancellation: DownloadCancellationState,
    private val scheduling: DownloadScheduling,
    private val scope: CoroutineScope,
    private val taskStore: DownloadTaskStore,
    private val downloadTransferAdmission: DownloadTransferAdmission,
    private val downloadPostCoreOperationRecovery: DownloadPostCoreOperationRecovery,
    private val downloadBatchHostScheduling: DownloadBatchHostScheduling,
    private val downloadTaskPresentationUpdates: DownloadTaskPresentationUpdates,
    private val downloadBatchStartup: DownloadBatchStartup
) {
    internal fun scheduleUserDownload(
        context: Context,
        song: SongItem,
        skipTrafficRiskPrompt: Boolean,
        preserveStaging: Boolean = false,
        replacingAttemptId: Long? = null,
        requestedAdmissionTicket: Long? = null,
        manualRetry: Boolean = false,
        quality: DownloadQualityChoice = DownloadQualityChoice.FromSettings
    ) {
        val appContext = context.applicationContext
        // 电台没有结尾，存不成文件
        if (song.isServerRadio() || LocalSongSupport.isLocalSong(song, appContext)) return
        // 请求创建时记录代次，清空开始后旧协程只能退出不能重新登记任务
        val songKey = song.stableKey()
        val capturedAdmissionTicket = requestedAdmissionTicket
            ?: admission.openDownloadAdmissionTicketOrNull(
                context = appContext,
                stableKey = songKey
            )
        scope.launch {
            // 问过就先放下，回答以后带着选好的音质重新开始
            if (DownloadQualityQuestions.ask(appContext, listOf(song), isBatch = false, quality)) return@launch
            val deletionSettled = catalogDeletion.awaitDownloadedSongDeletion(setOf(songKey))
            if (!deletionSettled) {
                val deferred = deleteWaitingTasks.deferDownloadForDeleteCleanup(
                    context = appContext,
                    songs = listOf(song),
                    userInitiated = true,
                    admissionTicket = capturedAdmissionTicket,
                    chosenAudioQuality = quality.chosen
                )
                if (!deferred) {
                    NPLogger.d(
                        TAG,
                        "删除清理等待意图已过期，放弃单曲下载请求: song=${song.name}"
                    )
                } else {
                    deleteWaitingTasks.scheduleDeleteCleanupRetry(
                        context = appContext,
                        songKeys = setOf(songKey),
                        admissionTicket = capturedAdmissionTicket
                    )
                }
                return@launch
            }
            val admissionTicket = capturedAdmissionTicket
                ?: admission.awaitDownloadAdmissionTicket(
                    context = appContext,
                    stableKey = songKey
                )
            val state = UserDownloadAdmissionState(quality.chosen)
            val admitted = admission.admitDownloadMutation(
                context = appContext,
                admissionTicket = admissionTicket,
                stableKey = songKey
            ) admission@{
                // 流量检查和写入任务用同一次读到的网络：检查完才切到流量时，任务仍只走 WIFI
                val networkType = appContext.currentDownloadNetworkTypeOrNull()
                state.requiresWifiNetwork = networkType == null || networkType == TrafficNetworkType.WIFI
                if (!prepareUserDownloadAdmission(appContext, song, songKey, skipTrafficRiskPrompt, networkType, state)) {
                    return@admission
                }
                if (reuseInFlightUserDownload(
                        appContext, song, songKey, admissionTicket, replacingAttemptId, manualRetry, state
                    )
                ) {
                    return@admission
                }
                return@admission stageUserDownload(
                    appContext, song, replacingAttemptId, admissionTicket, preserveStaging, manualRetry, state
                )
            }
            if (admitted) {
                state.inFlightRequestToRecover?.let { request ->
                    if (manualRetry && requiresDownloadFinalizationRecovery(state.inFlightStateToRecover)) {
                        downloadPostCoreOperationRecovery.recoverPostCoreDownloadOperation(
                            context = appContext,
                            song = request.song,
                            operationId = request.operationId,
                            expectedAttemptId = request.attemptId,
                            admissionTicket = admissionTicket,
                            expeditedAssetEnrichment = true
                        )
                    } else {
                        if (manualRetry) {
                            downloadTransferAdmission.requestManualRetryTransferBoost(request)
                        }
                        downloadBatchHostScheduling.recoverInFlightDownloadOperations(
                            context = appContext,
                            requests = listOf(request),
                            admissionTicket = admissionTicket
                        )
                    }
                }
                if (state.operationPersisted) {
                    // 新 operation 已经落盘后立即唤醒共享泵，避免依赖下一次
                    // 网络回调或 WorkManager 的不确定调度延迟
                    scheduling.wakeDownloadExecutionPump(
                        context = appContext,
                        reason = "user_download_queued"
                    )
                }
            }
            if (!admitted) {
                NPLogger.d(TAG, "清空任务已使单曲下载请求过期: song=${song.name}")
            }
        }
    }

    private suspend fun prepareUserDownloadAdmission(
        appContext: Context,
        song: SongItem,
        songKey: String,
        skipTrafficRiskPrompt: Boolean,
        networkType: TrafficNetworkType?,
        state: UserDownloadAdmissionState
    ): Boolean {
        if (!cancellationRecovery.clearSongCancellationForFreshStart(appContext, setOf(songKey))) {
            NPLogger.w(
                TAG,
                "单曲下载暂缓，旧取消 operation 快照尚未完成: song=${song.name}"
            )
            return false
        }
        if (
            downloadBatchHostScheduling.maybeRequestTrafficRiskDownloadConfirmation(
                context = appContext,
                songs = listOf(song),
                isBatch = false,
                skipTrafficRiskPrompt = skipTrafficRiskPrompt,
                networkType = networkType,
                quality = state.chosenAudioQuality
            )
        ) {
            return false
        }
        return true
    }

    private suspend fun reuseInFlightUserDownload(
        appContext: Context,
        song: SongItem,
        songKey: String,
        admissionTicket: Long,
        replacingAttemptId: Long?,
        manualRetry: Boolean,
        state: UserDownloadAdmissionState
    ): Boolean {
        val existingInFlightRequest = DownloadExecutionRoomStore
            .findReadableOperationsBySongKeys(
                context = appContext,
                songKeys = listOf(songKey),
                states = IN_FLIGHT_OPERATION_STATES,
                excludeUserStoppedOperations = true,
                excludedOperationIds = downloadCancellation.operationIdsOrEmpty(songKey)
            )[songKey]
            ?.takeIf { request -> request.song.stableKey() == songKey }
        if (existingInFlightRequest != null) {
            state.inFlightRequestToRecover = admission.promoteUserInitiatedInFlightRequests(
                context = appContext,
                requests = listOf(existingInFlightRequest),
                userInitiated = true,
                requiresWifiNetwork = state.requiresWifiNetwork
            ).single()
            state.inFlightStateToRecover = DownloadExecutionRoomStore.state(
                context = appContext,
                operationId = existingInFlightRequest.operationId
            )
            if (requiresDownloadFinalizationRecovery(state.inFlightStateToRecover)) {
                downloadPostCoreOperationRecovery.restorePostCoreDownloadTask(
                    appContext, existingInFlightRequest, admissionTicket,
                    expectedRetryAttemptId = replacingAttemptId.takeIf { manualRetry }
                )
            }
            state.operationPersisted = true
            NPLogger.d(
                TAG,
                "单曲下载复用执行中 operation 并提升用户重试意图: " +
                    "song=${song.name}, operationId=${existingInFlightRequest.operationId}"
            )
            return true
        }
        return false
    }

    private suspend fun stageUserDownload(
        appContext: Context,
        song: SongItem,
        replacingAttemptId: Long?,
        admissionTicket: Long,
        preserveStaging: Boolean,
        manualRetry: Boolean,
        state: UserDownloadAdmissionState
    ) {
        val stagedQueue = admission.stageAndPromotePendingDownloadQueue(
            context = appContext,
            songs = listOf(song),
            userInitiated = true,
            requiresWifiNetworkOverride = state.requiresWifiNetwork,
            chosenAudioQuality = state.chosenAudioQuality
        )
        val operationId = stagedQueue.operationIds.singleOrNull()
        if (operationId == null) {
            NPLogger.w(TAG, "持久化下载 operation 失败: song=${song.name}")
            return
        }
        state.operationPersisted = true
        var operationState = DownloadExecutionRoomStore.state(appContext, operationId)
        val persistedRequest = DownloadExecutionRoomStore.read(appContext, operationId)
        if (persistedRequest?.song?.stableKey() != song.stableKey()) {
            NPLogger.w(
                TAG,
                "持久化下载 operation 未确认，保留队列等待恢复: song=${song.name}"
            )
            return
        }
        if (
            operationState == WAITING_STORAGE_MUTATION_OPERATION_STATE ||
                ManagedDownloadDirectoryMutationFence.isActive(appContext)
        ) {
            taskStore.updateTaskStatus(
                songKey = song.stableKey(),
                status = DownloadStatus.WAITING_NETWORK,
                expectedAttemptId = replacingAttemptId
            )
            NPLogger.d(
                TAG,
                "单曲下载恢复已登记等待目录迁移: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return
        }
        if (operationState == METADATA_ACTION_REQUIRED_OPERATION_STATE) {
            // 旧版本把写不了内嵌标签的下载停在这里；现在收尾会直接以 sidecar 完成
            val reopened = DownloadExecutionRoomStore.updateState(
                context = appContext,
                operationId = operationId,
                state = "ASSETS_ENRICHING"
            )
            if (!reopened) {
                NPLogger.w(
                    TAG,
                    "无法重新打开等待元信息处理的下载收尾: " +
                        "song=${song.name}, operationId=$operationId"
                )
                return
            }
            operationState = DownloadExecutionRoomStore.state(appContext, operationId)
        }
        if (operationState in IN_FLIGHT_OPERATION_STATES) {
            state.inFlightRequestToRecover = persistedRequest
            if (requiresDownloadFinalizationRecovery(operationState)) {
                downloadPostCoreOperationRecovery.restorePostCoreDownloadTask(
                    appContext, persistedRequest, admissionTicket,
                    expectedRetryAttemptId = replacingAttemptId.takeIf { manualRetry }
                )
            }
            NPLogger.d(
                TAG,
                "单曲下载复用并检查执行中的 operation: " +
                    "song=${song.name}, operationId=$operationId"
            )
            return
        }
        if (operationState !in REUSABLE_OPERATION_STATES) {
            NPLogger.w(
                TAG,
                "单曲下载 operation 不可调度: song=${song.name}, state=$operationState"
            )
            return
        }
        return enqueueUserDownload(
            appContext, song, operationId, persistedRequest, replacingAttemptId, preserveStaging, manualRetry
        )
    }

    private suspend fun enqueueUserDownload(
        appContext: Context,
        song: SongItem,
        operationId: String,
        persistedRequest: DownloadExecutionRequest,
        replacingAttemptId: Long?,
        preserveStaging: Boolean,
        manualRetry: Boolean
    ) {
        val request = persistedRequest.copy(
            preserveStaging = persistedRequest.preserveStaging || preserveStaging,
            userInitiated = true
        )
        taskStore.updateTaskStatus(
            songKey = song.stableKey(),
            status = DownloadStatus.QUEUED,
            expectedAttemptId = replacingAttemptId
        )
        DownloadExecutionRoomStore.upsert(
            context = appContext,
            request = request,
            state = "QUEUED"
        )
        if (manualRetry) {
            downloadTransferAdmission.requestManualRetryTransferBoost(request)
        }
        downloadTaskPresentationUpdates.publishDownloadStage(
            song = song,
            stage = DownloadStage.WAITING_HOST,
            operationId = operationId,
            attemptId = taskStore.findTask(song.stableKey())?.attemptId
        )
        val schedule = DownloadExecutionHosts.default.schedule(
            context = appContext,
            request = request
        )
        if (schedule is DownloadExecutionSchedule.Deferred) {
            NPLogger.d(
                TAG,
                "单曲下载已登记等待全局宿主槽位: " +
                    "song=${song.name}, operationId=$operationId"
            )
        } else if (schedule is DownloadExecutionSchedule.Rejected) {
            val retryMarked = runCatching {
                DownloadExecutionRoomStore.markScheduleRejectedRetryable(
                    context = appContext,
                    operationId = operationId,
                    stableKey = song.stableKey(),
                    errorCode = "OS_HOST_REJECTED"
                )
            }.onFailure { error ->
                NPLogger.w(TAG, "写入单曲 operation 重试状态失败: ${error.message}", error)
            }.getOrDefault(false)
            if (!retryMarked) {
                val latestState = runCatching {
                    DownloadExecutionRoomStore.state(appContext, operationId)
                }.logFallback(TAG) { "调度失败后读取下载状态失败: operationId=$operationId" }.getOrNull()
                val latestRequest = runCatching {
                    DownloadExecutionRoomStore.read(appContext, operationId)
                }.logFallback(TAG) { "调度失败后读取下载请求失败: operationId=$operationId" }.getOrNull()
                if (
                    resolveBatchOperationScheduleAction(
                        operationState = latestState,
                        requestMatchesSong =
                            latestRequest?.song?.stableKey() == song.stableKey()
                    ) == BatchOperationScheduleAction.HANDED_OFF
                ) {
                    NPLogger.d(
                        TAG,
                        "单曲下载调度竞态中 operation 已被接管: " +
                            "song=${song.name}, operationId=$operationId, " +
                            "state=$latestState"
                    )
                    return
                }
            }
            NPLogger.w(
                TAG,
                "OS 下载宿主调度失败: song=${song.name}, reason=${schedule.reason}"
            )
        }
    }

    internal fun startWithQuality(context: Context, request: DownloadQualityRequest, quality: DownloadAudioQualitySelection) =
        start(context, request.songs, request.isBatch, skipTrafficRiskPrompt = false, DownloadQualityChoice.Chosen(quality), request.onStarted)

    internal fun confirmTrafficRiskDownloadImpl(
        context: Context,
        request: TrafficRiskDownloadRequest
    ) {
        val quality = request.quality?.let(DownloadQualityChoice::Chosen) ?: DownloadQualityChoice.FromSettings
        start(context, request.songs, request.isBatch, skipTrafficRiskPrompt = true, quality, request.onStarted)
    }

    private fun start(
        context: Context, songs: List<SongItem>, isBatch: Boolean, skipTrafficRiskPrompt: Boolean,
        quality: DownloadQualityChoice, onStarted: () -> Unit
    ) {
        if (isBatch) {
            downloadBatchStartup.startBatchDownload(context, songs, skipTrafficRiskPrompt, onStarted = onStarted, quality = quality)
            return
        }
        songs.firstOrNull()?.let { song -> scheduleUserDownload(context, song, skipTrafficRiskPrompt, quality = quality) }
    }
}
