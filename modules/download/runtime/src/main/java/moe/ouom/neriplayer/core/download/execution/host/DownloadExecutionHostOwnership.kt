package moe.ouom.neriplayer.core.download.execution.host

import java.util.concurrent.ConcurrentHashMap
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadExecutionSchedule
import moe.ouom.neriplayer.data.model.stableKey

/** 调度期间绑定的清空代次和 operation 身份，避免长 I/O 返回后越过新代次 */
internal data class ScheduleTicket(
    val operationId: String,
    val stableKey: String,
    val attemptId: Long?,
    val attemptBound: Boolean,
    val clearEpoch: Long
)

internal data class BackendOwner(
    val ticket: ScheduleTicket,
    val backend: DownloadExecutionSchedule.Backend
)

/** transfer lane 的唯一 owner，避免旧 execute 的 finally 释放新 attempt 的槽位 */
internal data class TransferSlotOwner(
    val token: Long,
    val attemptId: Long?,
    val ticket: ScheduleTicket?,
    /** 仅生产传输会携带真实 permit owner，测试和旧调用保持 null */
    val transferPermitOwnerKey: String? = null
)

internal class DownloadExecutionAdmission {
    val executionAdmissionLock = Any()

    private val executingOperationIds = ConcurrentHashMap.newKeySet<String>()

    private val systemRetryStopOperationIds = ConcurrentHashMap.newKeySet<String>()

    private val explicitSchedulerStopOperationIds = ConcurrentHashMap.newKeySet<String>()

    private val hostAdmissionOwners = ConcurrentHashMap<String, ScheduleTicket>()

    fun isExecuting(operationId: String): Boolean = executingOperationIds.contains(operationId)
    fun claimExecution(operationId: String): Boolean = executingOperationIds.add(operationId)
    fun finishExecution(operationId: String): Boolean = executingOperationIds.remove(operationId)

    fun isSystemRetryStopPending(operationId: String): Boolean = systemRetryStopOperationIds.contains(operationId)
    fun markSystemRetryStop(operationId: String): Boolean = systemRetryStopOperationIds.add(operationId)
    fun clearSystemRetryStop(operationId: String): Boolean = systemRetryStopOperationIds.remove(operationId)

    fun isExplicitSchedulerStopPending(operationId: String): Boolean = explicitSchedulerStopOperationIds.contains(operationId)
    fun markExplicitSchedulerStop(operationId: String): Boolean = explicitSchedulerStopOperationIds.add(operationId)
    fun clearExplicitSchedulerStop(operationId: String): Boolean = explicitSchedulerStopOperationIds.remove(operationId)

    fun containsAdmissionOwner(operationId: String): Boolean = hostAdmissionOwners.containsKey(operationId)
    fun admissionOwner(operationId: String): ScheduleTicket? = hostAdmissionOwners[operationId]
    fun addAdmittedOperationIdsTo(destination: MutableSet<String>) {
        destination.addAll(hostAdmissionOwners.keys)
    }
    fun setAdmissionOwner(operationId: String, ticket: ScheduleTicket) {
        hostAdmissionOwners[operationId] = ticket
    }
    fun registerAdmissionOwner(operationId: String, ticket: ScheduleTicket): ScheduleTicket? =
        hostAdmissionOwners.putIfAbsent(operationId, ticket)
    fun removeAdmissionOwner(operationId: String, ticket: ScheduleTicket): Boolean =
        hostAdmissionOwners.remove(operationId, ticket)
}

internal class DownloadExecutionScheduleOwnership {
    val backendOwnershipLock = Any()

    private val operationIdsBySongKey = ConcurrentHashMap<String, String>()

    private val backendOwners = ConcurrentHashMap<String, BackendOwner>()

    private val scheduleOwners = ConcurrentHashMap<String, ScheduleTicket>()

    fun operationForSong(songKey: String): String? = operationIdsBySongKey[songKey]
    fun addIndexedOperationIdsTo(destination: MutableSet<String>) {
        destination.addAll(operationIdsBySongKey.values)
    }
    fun indexOperation(songKey: String, operationId: String) {
        operationIdsBySongKey[songKey] = operationId
    }
    fun removeSongOperation(songKey: String, operationId: String): Boolean =
        operationIdsBySongKey.remove(songKey, operationId)
    fun removeOperationsFromIndex(operationIds: Set<String>) {
        operationIdsBySongKey.entries.removeIf { entry -> entry.value in operationIds }
    }
    fun clearSongIndex() = operationIdsBySongKey.clear()

    fun scheduleOwner(operationId: String): ScheduleTicket? = scheduleOwners[operationId]
    fun registerScheduleOwner(operationId: String, ticket: ScheduleTicket): ScheduleTicket? =
        scheduleOwners.putIfAbsent(operationId, ticket)
    fun replaceScheduleOwner(operationId: String, previous: ScheduleTicket, next: ScheduleTicket): Boolean =
        scheduleOwners.replace(operationId, previous, next)
    fun removeScheduleOwner(operationId: String): ScheduleTicket? = scheduleOwners.remove(operationId)
    fun removeScheduleOwner(operationId: String, ticket: ScheduleTicket): Boolean =
        scheduleOwners.remove(operationId, ticket)
    fun clearScheduleOwners() = scheduleOwners.clear()

    fun backendOwner(operationId: String): BackendOwner? = backendOwners[operationId]
    fun setBackendOwner(operationId: String, owner: BackendOwner) {
        backendOwners[operationId] = owner
    }
    fun removeBackendOwner(operationId: String): BackendOwner? = backendOwners.remove(operationId)
    fun removeBackendOwner(operationId: String, owner: BackendOwner): Boolean = backendOwners.remove(operationId, owner)
    fun clearBackendOwners() = backendOwners.clear()
}
