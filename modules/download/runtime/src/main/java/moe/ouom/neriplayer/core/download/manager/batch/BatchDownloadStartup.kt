package moe.ouom.neriplayer.core.download.manager.batch

import moe.ouom.neriplayer.core.download.execution.persistence.IN_FLIGHT_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.REUSABLE_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.SQLITE_IN_QUERY_CHUNK_SIZE
import moe.ouom.neriplayer.data.identity.stableKey

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.execution.clear.ManagedDownloadDirectoryMutationFence
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.data.model.stableKey

// 只串行批次建队和首窗准备，传输宿主与取消路径不获取这把锁
private val batchDownloadStartupMutex = Mutex()

internal fun <T : Any> CoroutineScope.launchBatchDownloadStartup(
    beforeStartup: suspend CoroutineScope.() -> T?,
    block: suspend CoroutineScope.(T) -> Unit
): Job = launch {
    val input = beforeStartup() ?: return@launch
    batchDownloadStartupMutex.withLock {
        block(input)
    }
}

internal suspend fun GlobalDownloadManager.resumeOwnedBatchDownloadRequests(
    context: Context,
    requests: List<DownloadExecutionRequest>,
    admissionTicket: Long,
    userInitiated: Boolean
) {
    if (requests.isEmpty()) return
    var inFlightRequests = emptyList<DownloadExecutionRequest>()
    val admitted = admission.admitDownloadMutationForStableKeys(
        context, admissionTicket, requests.map { it.song.stableKey() }
    ) { admittedKeys ->
        val currentRequests = requests.filter { request ->
            request.song.stableKey() in admittedKeys && admission.isDownloadAdmissionTicketCurrent(
                context, admissionTicket, request.song.stableKey(), request.operationId
            ) && request.operationId !in downloadCancellation.operationIdsOrEmpty(request.song.stableKey())
        }
        val promoted = admission.promoteUserInitiatedInFlightRequests(context, currentRequests, userInitiated)
        val operationIds = promoted.map(DownloadExecutionRequest::operationId)
        if (!ManagedDownloadDirectoryMutationFence.isActive(context)) {
            operationIds.chunked(SQLITE_IN_QUERY_CHUNK_SIZE).forEach { ids ->
                DownloadExecutionRoomStore.promoteWaitingStorageMutations(context, ids)
            }
        }
        val headers = DownloadExecutionRoomStore.readOperationHeaders(context, operationIds)
        if (headers.values.any { it.state in REUSABLE_OPERATION_STATES }) {
            scheduling.wakeDownloadExecutionPump(context, reason = "existing_batch_selected")
        }
        inFlightRequests = promoted.filter { request ->
            headers[request.operationId]?.state in IN_FLIGHT_OPERATION_STATES
        }
    }
    if (admitted) {
        recoverInFlightDownloadOperations(context, inFlightRequests, admissionTicket)
    }
}
