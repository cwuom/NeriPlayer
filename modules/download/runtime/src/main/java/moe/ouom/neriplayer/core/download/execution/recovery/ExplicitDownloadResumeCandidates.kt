package moe.ouom.neriplayer.core.download.execution.recovery

import moe.ouom.neriplayer.data.identity.stableKey

import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.DownloadExecutionSchedule
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.worker.ForegroundDownloadWorker
import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.download.presentation.ExplicitDownloadResumeCandidate
import moe.ouom.neriplayer.core.download.presentation.visibleExplicitResumeCandidates
import moe.ouom.neriplayer.data.model.stableKey

private val EXPLICIT_RESUME_OPERATION_STATES = listOf(
    "PENDING_QUEUE",
    "QUEUED",
    "RUNNING",
    "COMMITTING",
    "CORE_COMMITTED",
    "ASSETS_ENRICHING",
    "DEGRADED_COMPLETE",
    "RETRYABLE",
    "STOPPED"
)

/** [activeSongKeys] 里的歌正在下载，不用再问要不要继续 */
suspend fun loadExplicitDownloadResumeCandidates(
    context: Context,
    activeSongKeys: Set<String> = emptySet()
): List<ExplicitDownloadResumeCandidate> = withContext(Dispatchers.IO) {
    val appContext = context.applicationContext
    // 安卓 14 才有用户发起的传输任务，更早的系统从不需要手动继续，不必把整个队列读一遍
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
        PersistentDownloadClearFenceStore.isActive(appContext)
    ) {
        return@withContext emptyList()
    }
    val entries = DownloadExecutionRoomStore.listByStatesAnyLibrary(
        context = appContext,
        states = EXPLICIT_RESUME_OPERATION_STATES,
        skipSongKeys = activeSongKeys
    )
    val candidates = entries.mapNotNull { entry ->
        val request = entry.request
        if (!request.userInitiated) {
            return@mapNotNull null
        }
        if (!DownloadExecutionHosts.default.requiresExplicitResume(
                context = appContext,
                operationId = request.operationId
            )
        ) {
            return@mapNotNull null
        }
        ExplicitDownloadResumeCandidate(
            operationId = request.operationId,
            song = request.song,
            queueOrder = entry.queueOrder
        )
    }
    visibleExplicitResumeCandidates(
        candidates = candidates,
        activeSongKeys = activeSongKeys
    )
}

/** schedules the original operation after the user explicitly chooses continue */
suspend fun resumeExplicitDownload(
    context: Context,
    candidate: ExplicitDownloadResumeCandidate
): DownloadExecutionSchedule = withContext(Dispatchers.IO) {
    val appContext = context.applicationContext
    val stableKey = candidate.song.stableKey()
    if (PersistentDownloadClearFenceStore.isActive(appContext)) {
        return@withContext DownloadExecutionSchedule.Rejected(
            "download clear is in progress"
        )
    }
    if (!DownloadExecutionRoomStore.prepareExplicitResume(
            context = appContext,
            operationId = candidate.operationId,
            stableKey = stableKey
        )
    ) {
        return@withContext DownloadExecutionSchedule.Rejected(
            "operation is no longer resumable"
        )
    }
    val persistedRequest = DownloadExecutionRoomStore.read(
        context = appContext,
        operationId = candidate.operationId
    )?.takeIf { request -> request.song.stableKey() == stableKey }
        ?: run {
            DownloadExecutionRoomStore.restoreExplicitStop(
                context = appContext,
                operationId = candidate.operationId,
                stableKey = stableKey,
                errorCode = "EXPLICIT_RESUME_MISSING_OPERATION"
            )
            return@withContext DownloadExecutionSchedule.Rejected(
                "operation is no longer resumable"
            )
        }
    val request = buildExplicitResumeRequest(candidate, persistedRequest)
    if (PersistentDownloadClearFenceStore.isActive(appContext)) {
        cancelExplicitResumeDuringClear(
            context = appContext,
            operationId = candidate.operationId
        )
        return@withContext DownloadExecutionSchedule.Rejected(
            "download clear is in progress"
        )
    }
    val schedule = DownloadExecutionHosts.default.schedule(
        context = appContext,
        request = request
    )
    if (schedule is DownloadExecutionSchedule.Rejected) {
        if (PersistentDownloadClearFenceStore.isActive(appContext)) {
            cancelExplicitResumeDuringClear(
                context = appContext,
                operationId = candidate.operationId
            )
        } else {
            // 宿主暂时拒绝不代表用户撤销继续，保留已落盘意图交给有网络约束的共享泵
            ForegroundDownloadWorker.schedulePump(appContext)
            return@withContext DownloadExecutionSchedule.Deferred("explicit resume persisted")
        }
    }
    schedule
}

private suspend fun cancelExplicitResumeDuringClear(
    context: Context,
    operationId: String
) {
    runCatching {
        DownloadExecutionRoomStore.requestCancel(
            context = context,
            operationId = operationId
        )
    }
}

internal fun buildExplicitResumeRequest(
    candidate: ExplicitDownloadResumeCandidate,
    persistedRequest: DownloadExecutionRequest
): DownloadExecutionRequest {
    require(persistedRequest.operationId == candidate.operationId) {
        "persisted operation must match the resume candidate"
    }
    require(persistedRequest.song.stableKey() == candidate.song.stableKey()) {
        "persisted song must match the resume candidate"
    }
    return persistedRequest.copy(
        preserveStaging = true,
        userInitiated = true
    )
}
