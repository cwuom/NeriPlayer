package moe.ouom.neriplayer.core.download.execution.host

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.channels.Channel
import moe.ouom.neriplayer.data.model.download.normalizeDownloadOperationId

internal class DownloadExecutionTransferOwnership {
    /** 传输槽位只保留到 Core Commit，后续 enrichment 不再占用共享泵窗口 */
    private val activeTransferOwners = ConcurrentHashMap<String, TransferSlotOwner>()

    /** 泵已选中但尚未完成 execute claim 的保留位，避免外部 worker 竞态超发 */
    private val transferReservationOwners = ConcurrentHashMap<String, TransferSlotOwner>()

    private val transferOwnerSequence = AtomicLong(0L)

    private val transferReleaseInFlightTokens = ConcurrentHashMap.newKeySet<Long>()

    /** Core Commit 的 durable 释放失败时保留 owner，等待同一 token 的回调重试 */
    private val transferReleasePendingTokens = ConcurrentHashMap.newKeySet<Long>()

    /**
     * 释放通知只负责唤醒泵，具体 operation 身份放在集合里保留，避免多个
     * Core Commit 在同一帧内发送时被 CONFLATED 通道覆盖
     */
    private val transferReleaseSignals = Channel<String>(Channel.CONFLATED)

    private val pendingTransferReleaseOperationIds = ConcurrentHashMap.newKeySet<String>()

    internal fun signalTransferRelease(operationId: String) {
        val normalizedId = normalizeDownloadOperationId(operationId) ?: return
        pendingTransferReleaseOperationIds.add(normalizedId)
        transferReleaseSignals.trySend(normalizedId)
    }

    internal fun drainTransferReleaseOperationIds(signalOperationId: String): Set<String> {
        val operationIds = linkedSetOf<String>()
        normalizeDownloadOperationId(signalOperationId)?.let(operationIds::add)
        operationIds += pendingTransferReleaseOperationIds
        operationIds.forEach(pendingTransferReleaseOperationIds::remove)
        return operationIds
    }

    internal fun nextTransferOwnerToken(): Long {
        return transferOwnerSequence.incrementAndGet().coerceAtLeast(1L)
    }

    internal fun hasPendingTransferReleaseLocked(operationId: String): Boolean {
        val owner = activeTransferOwners[operationId] ?: return false
        return transferReleasePendingTokens.contains(owner.token)
    }

    val onTransferRelease get() = transferReleaseSignals.onReceive

    fun activeEntries(): List<Map.Entry<String, TransferSlotOwner>> = activeTransferOwners.entries.toList()
    fun activeOwner(operationId: String): TransferSlotOwner? = activeTransferOwners[operationId]
    fun activeCount(): Int = activeTransferOwners.size
    fun containsActiveOwner(operationId: String): Boolean = activeTransferOwners.containsKey(operationId)
    fun setActiveOwner(operationId: String, owner: TransferSlotOwner) {
        activeTransferOwners[operationId] = owner
    }
    fun removeActiveOwner(operationId: String, owner: TransferSlotOwner): Boolean =
        activeTransferOwners.remove(operationId, owner)

    fun reservation(operationId: String): TransferSlotOwner? = transferReservationOwners[operationId]
    fun reservationCount(): Int = transferReservationOwners.size
    fun hasReservation(operationId: String): Boolean = transferReservationOwners.containsKey(operationId)
    fun setReservation(operationId: String, owner: TransferSlotOwner) {
        transferReservationOwners[operationId] = owner
    }
    fun removeReservation(operationId: String, owner: TransferSlotOwner): Boolean =
        transferReservationOwners.remove(operationId, owner)

    fun isReleaseInFlight(token: Long): Boolean = transferReleaseInFlightTokens.contains(token)
    fun beginRelease(token: Long): Boolean = transferReleaseInFlightTokens.add(token)
    fun endRelease(token: Long): Boolean = transferReleaseInFlightTokens.remove(token)
    fun isReleasePending(token: Long): Boolean = transferReleasePendingTokens.contains(token)
    fun markReleasePending(token: Long): Boolean = transferReleasePendingTokens.add(token)
    fun clearReleasePending(token: Long): Boolean = transferReleasePendingTokens.remove(token)
}
