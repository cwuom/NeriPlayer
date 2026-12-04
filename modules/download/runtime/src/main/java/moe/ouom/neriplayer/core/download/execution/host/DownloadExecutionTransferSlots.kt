package moe.ouom.neriplayer.core.download.execution.host

import android.content.Context
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionOperationStore
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.download.DownloadExecutionRequest
import moe.ouom.neriplayer.data.model.download.normalizeDownloadOperationId
import moe.ouom.neriplayer.data.model.stableKey

internal class DownloadExecutionTransferSlots(
    private val operationStore: DownloadExecutionOperationStore,
    private val admission: DownloadExecutionAdmission,
    private val transferOwnership: DownloadExecutionTransferOwnership,
    private val scheduling: DownloadExecutionHostScheduling,
    private val transferPermitOwnersProvider: () -> Set<String>
) {
    fun onTransferStarted(
        context: Context,
        operationId: String,
        attemptId: Long?,
        transferPermitOwnerKey: String?
    ): Long? {
        val normalizedId = normalizeDownloadOperationId(operationId) ?: return null
        if (attemptId != null && attemptId <= 0L) return null
        val normalizedAttemptId = attemptId
        val normalizedPermitOwnerKey = transferPermitOwnerKey
            ?.trim()
            ?.takeIf(String::isNotEmpty)
        if (transferPermitOwnerKey != null && normalizedPermitOwnerKey == null) {
            logTransferAdmissionRejected(
                operationId = normalizedId,
                attemptId = normalizedAttemptId,
                reason = "blank_permit_owner"
            )
            return null
        }
        val persistedRequest = try {
            operationStore.read(context.applicationContext, normalizedId)
        } catch (error: Throwable) {
            moe.ouom.neriplayer.common.logging.NPLogger.w(
                "DownloadExecutionHost",
                "读取 transfer attempt 失败，拒绝启动回调: " +
                    "operationId=$normalizedId, error=${error.message}",
                error
            )
            return null
        } ?: return null
        if (persistedRequest.attemptId != normalizedAttemptId) {
            logTransferAdmissionRejected(
                operationId = normalizedId,
                attemptId = normalizedAttemptId,
                reason = "persisted_attempt_mismatch"
            )
            return null
        }
        // 网络 permit 才是物理并发的唯一权威。Core Commit、网络断开或宿主停止
        // 的回调即使遗漏，也不能让旧的内存镜像永久占住下一首的补位窗口
        reconcileInactiveTransferOwners(context.applicationContext)
        val configuredCapacity = scheduling.configuredDownloadParallelism(context.applicationContext)
        return synchronized(admission.executionAdmissionLock) {
            if (!admission.isExecuting(normalizedId)) {
                logTransferAdmissionRejected(
                    operationId = normalizedId,
                    attemptId = normalizedAttemptId,
                    reason = "operation_not_executing"
                )
                return@synchronized null
            }
            val activeOwner = transferOwnership.activeOwner(normalizedId)
            if (activeOwner != null) {
                return@synchronized activeOwner
                    .takeIf { owner -> owner.attemptId == normalizedAttemptId }
                    ?.token
            }
            var reservation = transferOwnership.reservation(normalizedId)
            if (reservation != null && reservation.attemptId != normalizedAttemptId) {
                reservation = rebindTransferReservationForCurrentAttempt(
                    context = context.applicationContext,
                    operationId = normalizedId,
                    persistedRequest = persistedRequest,
                    reservation = reservation,
                    attemptId = normalizedAttemptId
                ) ?: run {
                    logTransferAdmissionRejected(
                        operationId = normalizedId,
                        attemptId = normalizedAttemptId,
                        reason = "reservation_attempt_mismatch"
                    )
                    return@synchronized null
                }
            }
            // 兼容旧调用时仍保持原有保护。生产调用已经持有真实 permit，重复
            // 使用宿主镜像限流会在网络切换或回调遗漏后产生错误拒绝
            if (
                normalizedPermitOwnerKey == null &&
                    transferOwnership.activeCount() >= configuredCapacity
            ) {
                logTransferAdmissionRejected(
                    operationId = normalizedId,
                    attemptId = normalizedAttemptId,
                    reason = "legacy_host_capacity_full"
                )
                return@synchronized null
            }
            val owner = reservation ?: TransferSlotOwner(
                token = transferOwnership.nextTransferOwnerToken(),
                attemptId = normalizedAttemptId,
                ticket = admission.admissionOwner(normalizedId)
            )
            if (reservation != null) {
                transferOwnership.removeReservation(normalizedId, reservation)
            }
            transferOwnership.setActiveOwner(normalizedId, owner.copy(
                attemptId = normalizedAttemptId,
                ticket = admission.admissionOwner(normalizedId) ?: owner.ticket,
                transferPermitOwnerKey = normalizedPermitOwnerKey
            ))
            owner.token
        }
    }

    /**
     * 真实 permit 已释放时，回收没有机会收到 Core Commit 或 finally 回调的内存
     * 槽位。仅处理携带 permit 身份的生产 owner，不触碰旧入口和测试的显式 owner
     */
    internal fun reconcileInactiveTransferOwners(context: Context? = null): Set<String> {
        val heldPermitOwners = runCatching {
            transferPermitOwnersProvider()
        }.onFailure { error ->
            moe.ouom.neriplayer.common.logging.NPLogger.w(
                "DownloadExecutionHost",
                "读取真实下载 permit 快照失败，跳过宿主槽位修复: ${error.message}",
                error
            )
        }.getOrNull() ?: return emptySet()
        val releasedOperationIds = synchronized(admission.executionAdmissionLock) {
            transferOwnership.activeEntries()
                .mapNotNull { (operationId, owner) ->
                    val permitOwnerKey = owner.transferPermitOwnerKey ?: return@mapNotNull null
                    if (permitOwnerKey in heldPermitOwners) return@mapNotNull null
                    if (!transferOwnership.removeActiveOwner(operationId, owner)) return@mapNotNull null
                    transferOwnership.endRelease(owner.token)
                    transferOwnership.clearReleasePending(owner.token)
                    operationId
                }
                .toSet()
        }
        releasedOperationIds.forEach(transferOwnership::signalTransferRelease)
        // Core Commit 的宿主准入持久化释放可能先失败。真实 permit 已经消失时，
        // 不能只清理内存 owner，否则后续多个失败会把 Room 准入窗口逐步占满
        context?.applicationContext?.let { appContext ->
            releasedOperationIds.forEach { operationId ->
                scheduling.releaseHostAdmissionIfIdle(appContext, operationId)
            }
        }
        if (releasedOperationIds.isNotEmpty()) {
            moe.ouom.neriplayer.common.logging.NPLogger.w(
                "DownloadExecutionHost",
                "真实 permit 已释放，回收失联传输槽位: " +
                    "operations=${releasedOperationIds.size}"
            )
        }
        return releasedOperationIds
    }

    fun onCoreCommitted(
        context: Context,
        operationId: String,
        attemptId: Long?,
        transferOwnerToken: Long?
    ): Boolean {
        val normalizedId = normalizeDownloadOperationId(operationId) ?: return false
        if (attemptId != null && attemptId <= 0L) return false
        if (transferOwnerToken == null) return false
        val normalizedAttemptId = attemptId
        val owner = synchronized(admission.executionAdmissionLock) {
            val current = transferOwnership.activeOwner(normalizedId) ?: return@synchronized null
            if (current.attemptId != normalizedAttemptId) return@synchronized null
            if (transferOwnerToken != current.token) {
                return@synchronized null
            }
            if (!transferOwnership.beginRelease(current.token)) {
                return@synchronized null
            }
            current
        } ?: return false

        // core commit 回调携带的 owner token 才是传输槽位的权威身份。持久
        // attempt 可能已经被重试/用户意图刷新，不能用它阻塞下一首补位。
        // 只有清空代次或歌曲身份发生变化时，才保留新代次的宿主准入。
        val admissionOwner = synchronized(admission.executionAdmissionLock) {
            admission.admissionOwner(normalizedId)
        }
        val shouldReleaseAdmission = admissionOwner == null ||
            owner.ticket?.let { ticket ->
                sameScheduleGeneration(admissionOwner, ticket)
            } == true
        if (!shouldReleaseAdmission) {
            moe.ouom.neriplayer.common.logging.NPLogger.d(
                "DownloadExecutionHost",
                "Core Commit 仅释放旧 transfer lane，保留新代次宿主准入: " +
                    "operationId=$normalizedId, callbackAttempt=$normalizedAttemptId, " +
                    "admissionOwner=$admissionOwner"
            )
        }

        val admissionReleased = if (!shouldReleaseAdmission) {
            true
        } else {
            runCatching {
                // runner.execute() 仍可能在 enrichment 阶段运行，不能调用只接受 idle 的释放入口
                operationStore.releaseHostAdmission(context.applicationContext, normalizedId)
            }.onFailure { error ->
                synchronized(admission.executionAdmissionLock) {
                    transferOwnership.endRelease(owner.token)
                    transferOwnership.markReleasePending(owner.token)
                }
                moe.ouom.neriplayer.common.logging.NPLogger.w(
                    "DownloadExecutionHost",
                    "Core Commit 后释放宿主准入失败，保留传输 owner 等待 finally/retry: " +
                        "operationId=$normalizedId, error=${error.message}",
                    error
                )
            }.isSuccess
        }
        if (!admissionReleased) return false

        val released = synchronized(admission.executionAdmissionLock) {
            val current = transferOwnership.activeOwner(normalizedId)
            if (current?.token != owner.token) {
                transferOwnership.endRelease(owner.token)
                false
            } else {
                transferOwnership.removeActiveOwner(normalizedId, current)
                transferOwnership.endRelease(owner.token)
                transferOwnership.clearReleasePending(owner.token)
                if (shouldReleaseAdmission) {
                    admissionOwner?.let { ticket ->
                        admission.removeAdmissionOwner(normalizedId, ticket)
                    }
                }
                true
            }
        }
        if (!released) return false
        transferOwnership.signalTransferRelease(normalizedId)
        scheduling.triggerDeferredSchedules(context.applicationContext)
        return true
    }

    /** 把多个释放事件折叠成一次唤醒，但不丢掉任何 operation 身份 */

    /**
     * 批量任务会先创建下载 task，随后在真正传输前把同一 operation 的 attempt
     * 刷新为 task 的当前身份。只要歌曲和清空代次未变，泵的预留位必须跟随该
     * 已持久化的身份，不能让旧 attempt 永久占住并发窗口
     */

    /** execute 结束时回收仍未提升为 active owner 的泵预留位 */

    internal fun logTransferAdmissionRejected(
        operationId: String,
        attemptId: Long?,
        reason: String
    ) {
        moe.ouom.neriplayer.common.logging.NPLogger.w(
            "DownloadExecutionHost",
            "拒绝传输槽位: operationId=$operationId, attemptId=$attemptId, " +
                "reason=$reason, active=${transferOwnership.activeCount()}, " +
                "reservations=${transferOwnership.reservationCount()}"
        )
    }

    internal fun reserveTransferSlot(
        operationId: String,
        attemptId: Long?,
        capacity: Int
    ): Long? {
        val normalizedId = normalizeDownloadOperationId(operationId) ?: return null
        if (attemptId != null && attemptId <= 0L) return null
        synchronized(admission.executionAdmissionLock) {
            if (
                admission.isExecuting(normalizedId) ||
                    transferOwnership.containsActiveOwner(normalizedId) ||
                    transferOwnership.hasReservation(normalizedId)
            ) {
                return null
            }
            if (transferOwnership.activeCount() + transferOwnership.reservationCount() >= capacity) {
                return null
            }
            val token = transferOwnership.nextTransferOwnerToken()
            transferOwnership.setReservation(normalizedId, TransferSlotOwner(
                token = token,
                attemptId = attemptId,
                ticket = null
            ))
            return token
        }
    }

    internal fun bindTransferReservationAttempt(
        operationId: String,
        ticket: ScheduleTicket
    ): Boolean {
        val normalizedId = normalizeDownloadOperationId(operationId) ?: return false
        synchronized(admission.executionAdmissionLock) {
            val reservation = transferOwnership.reservation(normalizedId) ?: return true
            if (
                reservation.attemptId != null &&
                    reservation.attemptId != ticket.attemptId
            ) {
                return false
            }
            transferOwnership.setReservation(normalizedId, reservation.copy(
                attemptId = ticket.attemptId,
                ticket = ticket
            ))
            return true
        }
    }

    internal fun rebindTransferReservationForCurrentAttempt(
        context: Context,
        operationId: String,
        persistedRequest: DownloadExecutionRequest,
        reservation: TransferSlotOwner,
        attemptId: Long?
    ): TransferSlotOwner? {
        val normalizedAttemptId = attemptId?.takeIf { it > 0L } ?: return null
        val ticket = reservation.ticket ?: return null
        if (
            reservation.attemptId != ticket.attemptId ||
                ticket.operationId != operationId ||
                ticket.stableKey != persistedRequest.song.stableKey() ||
                !isScheduleTicketCurrent(context, ticket)
        ) {
            return null
        }
        val admissionOwner = admission.admissionOwner(operationId)
        if (admissionOwner != null && !sameScheduleGeneration(admissionOwner, ticket)) {
            return null
        }
        val rebound = reservation.copy(attemptId = normalizedAttemptId)
        transferOwnership.setReservation(operationId, rebound)
        moe.ouom.neriplayer.common.logging.NPLogger.d(
            "DownloadExecutionHost",
            "传输预留位跟随当前 durable attempt: operationId=$operationId, " +
                "from=${reservation.attemptId}, to=$normalizedAttemptId"
        )
        return rebound
    }

    internal fun releaseTransferReservation(
        operationId: String,
        reservationToken: Long
    ) {
        val normalizedId = normalizeDownloadOperationId(operationId) ?: return
        val released = synchronized(admission.executionAdmissionLock) {
            val reservation = transferOwnership.reservation(normalizedId)
            if (reservation?.token != reservationToken) {
                false
            } else if (
                admission.isExecuting(normalizedId) &&
                    !transferOwnership.containsActiveOwner(normalizedId)
            ) {
                // 另一个宿主可能已经赢得 execute claim，保留泵预留位，
                // 让它在真正开始网络传输时完成交接
                false
            } else {
                transferOwnership.removeReservation(normalizedId, reservation)
                true
            }
        }
        if (released) transferOwnership.signalTransferRelease(normalizedId)
    }

    internal fun releaseUnclaimedTransferReservation(
        operationId: String,
        reservationToken: Long?
    ) {
        val normalizedId = normalizeDownloadOperationId(operationId) ?: return
        val token = reservationToken ?: return
        val released = synchronized(admission.executionAdmissionLock) {
            val reservation = transferOwnership.reservation(normalizedId)
            if (reservation?.token != token) {
                false
            } else {
                transferOwnership.removeReservation(normalizedId, reservation)
                true
            }
        }
        if (released) transferOwnership.signalTransferRelease(normalizedId)
    }

    internal fun transferLaneOccupancy(context: Context): Int {
        reconcileInactiveTransferOwners(context.applicationContext)
        return synchronized(admission.executionAdmissionLock) {
            transferOwnership.activeCount() + transferOwnership.reservationCount()
        }
    }

    internal fun releaseTransferSlot(
        operationId: String,
        attemptId: Long? = null,
        ticket: ScheduleTicket? = null
    ): Boolean {
        val normalizedId = normalizeDownloadOperationId(operationId) ?: return false
        if (attemptId != null && attemptId <= 0L) return false
        val released = synchronized(admission.executionAdmissionLock) {
            val owner = transferOwnership.activeOwner(normalizedId) ?: return@synchronized false
            if (owner.attemptId != attemptId) return@synchronized false
            if (ticket != null && owner.ticket != null && owner.ticket != ticket) {
                return@synchronized false
            }
            if (transferOwnership.isReleaseInFlight(owner.token)) {
                return@synchronized false
            }
            if (transferOwnership.isReleasePending(owner.token)) {
                return@synchronized false
            }
            transferOwnership.removeActiveOwner(normalizedId, owner)
        }
        if (released) transferOwnership.signalTransferRelease(normalizedId)
        return released
    }
}
