package moe.ouom.neriplayer.core.download.execution.host

import android.content.Context
import android.os.Build
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearFenceStore
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionOperationStore
import moe.ouom.neriplayer.core.download.execution.worker.ForegroundDownloadWorker
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.normalizeDownloadOperationId
import moe.ouom.neriplayer.data.model.stableKey

internal fun captureScheduleTicket(
    context: Context,
    request: DownloadExecutionRequest
): ScheduleTicket? {
    val stableKey = request.song.stableKey().trim().takeIf(String::isNotBlank)
        ?: return null
    val operationId = normalizeDownloadOperationId(request.operationId) ?: return null
    val normalizedAttemptId = request.attemptId?.takeIf { it > 0L }
    val ticket = ScheduleTicket(
        operationId = operationId,
        stableKey = stableKey,
        attemptId = normalizedAttemptId,
        attemptBound = normalizedAttemptId != null,
        clearEpoch = PersistentDownloadClearFenceStore.currentEpoch(context)
    )
    return ticket.takeIf { isScheduleTicketCurrent(context, it) }
}

internal fun isScheduleTicketCurrent(
    context: Context,
    ticket: ScheduleTicket
): Boolean {
    if (
        normalizeDownloadOperationId(ticket.operationId) != ticket.operationId ||
        ticket.stableKey.isBlank()
    ) {
        return false
    }
    if (
        PersistentDownloadClearFenceStore.isBlocked(
            context = context,
            stableKey = ticket.stableKey,
            operationId = ticket.operationId
        )
    ) {
        return false
    }
    return PersistentDownloadClearFenceStore.currentEpoch(context) == ticket.clearEpoch
}

internal fun sameScheduleGeneration(
    first: ScheduleTicket,
    second: ScheduleTicket
): Boolean {
    return first.operationId == second.operationId &&
        first.stableKey == second.stableKey &&
        first.clearEpoch == second.clearEpoch
}

internal class DownloadExecutionScheduleTickets(
    private val operationStore: DownloadExecutionOperationStore,
    private val sdkInt: Int,
    private val admission: DownloadExecutionAdmission,
    private val ownership: DownloadExecutionScheduleOwnership
) {
    internal fun newestScheduleAttempt(
        context: Context,
        request: DownloadExecutionRequest
    ): DownloadExecutionRequest {
        val persisted = operationStore.read(context, request.operationId)
            ?.takeIf { current ->
                current.operationId == request.operationId &&
                    current.song.stableKey() == request.song.stableKey()
            }
            ?: return request
        val requestedAttempt = request.attemptId?.takeIf { it > 0L } ?: 0L
        val persistedAttempt = persisted.attemptId?.takeIf { it > 0L } ?: 0L
        if (persistedAttempt > requestedAttempt) return persisted
        // 排队等槽位时用户可能重新选过音质，存下来的才是最新的
        return persisted.downloadAudioQuality?.let { request.copy(downloadAudioQuality = it) } ?: request
    }

    internal fun bindPersistedScheduleTicket(
        context: Context,
        ticket: ScheduleTicket,
        allowAttemptRebind: Boolean = false
    ): ScheduleTicket? {
        if (!isScheduleTicketCurrent(context, ticket)) return null
        val persisted = operationStore.read(context, ticket.operationId) ?: return null
        if (
            persisted.operationId != ticket.operationId ||
            persisted.song.stableKey() != ticket.stableKey ||
            !allowAttemptRebind &&
                ticket.attemptId != null && persisted.attemptId != ticket.attemptId
        ) {
            return null
        }
        return ticket.copy(
            attemptId = if (allowAttemptRebind) {
                persisted.attemptId?.takeIf { it > 0L }
            } else {
                ticket.attemptId ?: persisted.attemptId?.takeIf { it > 0L }
            },
            attemptBound = true
        )
    }

    internal fun isPersistedScheduleTicketCurrent(
        context: Context,
        ticket: ScheduleTicket
    ): Boolean {
        val persisted = operationStore.read(context, ticket.operationId) ?: return false
        return persisted.operationId == ticket.operationId &&
            persisted.song.stableKey() == ticket.stableKey &&
            if (ticket.attemptBound) {
                persisted.attemptId == ticket.attemptId
            } else {
                persisted.attemptId == null
            }
    }

    internal fun rebindCompatibleScheduleOwners(
        operationId: String,
        next: ScheduleTicket
    ) {
        ownership.scheduleOwner(operationId)?.let { owner ->
            if (sameScheduleGeneration(owner, next)) {
                ownership.replaceScheduleOwner(operationId, owner, next)
            }
        }
        synchronized(admission.executionAdmissionLock) {
            admission.admissionOwner(operationId)?.let { owner ->
                if (sameScheduleGeneration(owner, next)) {
                    admission.setAdmissionOwner(operationId, next)
                }
            }
        }
        synchronized(ownership.backendOwnershipLock) {
            ownership.backendOwner(operationId)?.let { owner ->
                if (sameScheduleGeneration(owner.ticket, next)) {
                    ownership.setBackendOwner(operationId, owner.copy(ticket = next))
                }
            }
        }
    }

    /**
     * 已取得 durable claim 的执行可以采用同一 operation 的最新 attempt，
     * 但清空代次、operationId 和 stableKey 仍必须保持不变
     *
     * 批次准备可能在执行开始后再次交接同一首歌，并已把 owner 换成更新的 attempt，
     * 同一代次的 owner 都属于这次执行，不能因此放弃
     */
    internal fun rebindExecutionOwners(
        operationId: String,
        previous: ScheduleTicket,
        next: ScheduleTicket
    ): Boolean {
        if (previous.operationId != operationId || next.operationId != operationId) {
            return false
        }
        val admissionRebound = synchronized(admission.executionAdmissionLock) {
            val owner = admission.admissionOwner(operationId) ?: return@synchronized false
            if (!sameScheduleGeneration(owner, next)) return@synchronized false
            admission.setAdmissionOwner(operationId, next)
            true
        }
        if (!admissionRebound) return false
        ownership.replaceScheduleOwner(operationId, previous, next)
        return synchronized(ownership.backendOwnershipLock) {
            val owner = ownership.backendOwner(operationId)
            when {
                owner == null || owner.ticket == next -> true
                !sameScheduleGeneration(owner.ticket, next) -> false
                else -> {
                    ownership.setBackendOwner(operationId, owner.copy(ticket = next))
                    true
                }
            }
        }
    }

    /** 删除与当前执行 ticket 对应的后端 owner */
    internal fun removeBackendOwnerIfMatches(
        operationId: String,
        ticket: ScheduleTicket
    ): Boolean {
        return synchronized(ownership.backendOwnershipLock) {
            val owner = ownership.backendOwner(operationId) ?: return@synchronized false
            if (owner.ticket != ticket) return@synchronized false
            ownership.removeBackendOwner(operationId, owner)
        }
    }

    internal fun isPersistedRequestIdentityCurrent(
        context: Context,
        request: DownloadExecutionRequest
    ): Boolean {
        val persisted = operationStore.read(context, request.operationId) ?: return false
        return persisted.operationId == request.operationId &&
            persisted.song.stableKey() == request.song.stableKey() &&
            request.attemptId?.takeIf { it > 0L } != null &&
            persisted.attemptId == request.attemptId
    }

    internal fun cancelBackendIfOwned(
        context: Context,
        operationId: String,
        ticket: ScheduleTicket
    ): Boolean {
        val owned = synchronized(ownership.backendOwnershipLock) {
            val owner = ownership.backendOwner(operationId) ?: return@synchronized false
            if (owner.ticket != ticket || !ownership.removeBackendOwner(operationId, owner)) {
                return@synchronized false
            }
            true
        }
        if (owned) {
            scheduledBackendCancellation(context, operationId)
        }
        return owned
    }

    internal fun scheduledBackendCancellation(context: Context, operationId: String) {
        if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        ) {
            runCatching { cancelUidt(context, operationId) }
        }
        runCatching { ForegroundDownloadWorker.cancel(context, operationId) }
    }
}
