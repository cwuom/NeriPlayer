package moe.ouom.neriplayer.core.download.execution.persistence.batch

import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchClearCapture
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchIdentity
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomAccess
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomWriteStore
import moe.ouom.neriplayer.core.download.execution.persistence.OperationIdentity
import android.content.Context
import androidx.room.withTransaction
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberTerminal
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchState
import moe.ouom.neriplayer.data.model.download.normalizeDownloadOperationId
import moe.ouom.neriplayer.data.model.stableKey

internal class DownloadExecutionRoomBatchLifecycle(
    private val access: DownloadExecutionRoomAccess,
    private val writes: DownloadExecutionRoomWriteStore
) {
    internal suspend fun updateBatchMembersForOperationImpl(
        context: Context,
        operationId: String,
        stableKey: String,
        attemptId: Long?,
        fractionMilli: Int,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val normalizedOperationId = normalizeDownloadOperationId(operationId) ?: return 0
        val normalizedKey = stableKey.trim().takeIf(String::isNotBlank) ?: return 0
        return database.withTransaction {
            val dao = database.downloadBatchDao()
            val incomingAttemptId = attemptId?.takeIf { it > 0L }
            dao.findMembersByOperation(normalizedOperationId)
                .filter { member ->
                    member.stableKey == normalizedKey &&
                        (incomingAttemptId == null ||
                            member.attemptId == null ||
                            member.attemptId == incomingAttemptId)
                }
                .sumOf { member ->
                    // operation 身份已经限定了批次边界；恢复回调缺少 attempt 时，
                    // 使用成员自身的 attempt 让 DAO 的 CAS 仍能命中旧版行
                    val effectiveAttemptId = member.attemptId ?: incomingAttemptId
                    dao.updateMemberFractionMaxCAS(
                        batchId = member.batchId,
                        stableKey = member.stableKey,
                        operationId = normalizedOperationId,
                        attemptId = effectiveAttemptId,
                        fraction = fractionMilli.coerceIn(0, 1000),
                        nowMs = nowMs
                    )
                }
        }
    }

    internal suspend fun beginBatchClearImpl(
        context: Context,
        clearEpoch: Long,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): DownloadBatchClearCapture {
        if (clearEpoch <= 0L) {
            return DownloadBatchClearCapture(
                identities = emptyList(),
                operationIdentities = emptyList(),
                stableKeys = emptySet()
            )
        }
        return database.withTransaction {
            val dao = database.downloadBatchDao()
            val identities = linkedSetOf<DownloadBatchIdentity>()
            val operationIdentities = linkedMapOf<String, OperationIdentity>()
            val stableKeys = linkedSetOf<String>()
            dao.findBatchesForClear(clearEpoch).forEach { batch ->
                val identity = DownloadBatchIdentity(
                    batchId = batch.batchId,
                    generation = batch.generation
                )
                if (
                    dao.markBatchClearingCAS(
                        batchId = batch.batchId,
                        generation = batch.generation,
                        clearEpoch = clearEpoch,
                        nowMs = nowMs
                    ) <= 0
                ) {
                    return@forEach
                }
                val members = dao.listMembers(batch.batchId)
                members.filter { member ->
                    member.terminalBits == DownloadBatchMemberTerminal.NONE
                }.forEach { member ->
                    stableKeys += member.stableKey
                    member.operationId
                        ?.trim()
                        ?.takeIf(String::isNotBlank)
                        ?.let { operationId ->
                            operationIdentities.putIfAbsent(
                                operationId,
                                OperationIdentity(
                                    operationId = operationId,
                                    stableKey = member.stableKey,
                                    createdAtMs = batch.createdAtMs
                                )
                            )
                        }
                }
                dao.markMembersCancelled(batch.batchId, nowMs)
                identities += identity
            }
            DownloadBatchClearCapture(
                identities = identities.toList(),
                operationIdentities = operationIdentities.values.toList(),
                stableKeys = stableKeys
            )
        }
    }

    internal suspend fun finalizeBatchClearImpl(
        context: Context,
        identities: Collection<DownloadBatchIdentity>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val distinctIdentities = identities.distinct()
        if (distinctIdentities.isEmpty()) return true
        return database.withTransaction {
            val dao = database.downloadBatchDao()
            distinctIdentities.all { identity ->
                dao.markMembersCancelled(identity.batchId, nowMs)
                dao.finalizeBatchClearingCAS(
                    batchId = identity.batchId,
                    generation = identity.generation,
                    nowMs = nowMs
                )
                val batch = dao.findBatch(identity.batchId, identity.generation)
                batch == null || batch.stateBits and DownloadBatchState.CLEARING == 0
            }
        }
    }

    internal suspend fun markBatchMembersCancelledImpl(
        context: Context,
        identity: DownloadBatchIdentity,
        stableKeys: Collection<String>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val keys = stableKeys.map(String::trim).filter(String::isNotBlank).distinct()
        if (keys.isEmpty()) return 0
        return database.withTransaction {
            val dao = database.downloadBatchDao()
            if (dao.findBatch(identity.batchId, identity.generation) == null) {
                return@withTransaction 0
            }
            keys.sumOf { stableKey ->
                dao.markMemberCancelled(
                    batchId = identity.batchId,
                    stableKey = stableKey,
                    nowMs = nowMs
                )
            }.also {
                dao.markCompletedIfAllMembersTerminal(
                    batchId = identity.batchId,
                    generation = identity.generation,
                    nowMs = nowMs
                )
            }
        }
    }

    internal suspend fun markAllOpenBatchesCancelledImpl(
        context: Context,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int = database.withTransaction {
        val dao = database.downloadBatchDao()
        dao.markMembersCancelledForAllOpenBatches(nowMs)
        dao.markAllOpenBatchesCancelled(nowMs)
    }

    internal suspend fun markBatchesNetworkWaitingImpl(
        context: Context,
        stableKeys: Collection<String>,
        networkGeneration: Long,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val keys = stableKeys.map(String::trim).filter(String::isNotBlank).toSet()
        if (keys.isEmpty()) return 0
        require(networkGeneration >= 0L) { "networkGeneration must not be negative" }
        return database.withTransaction {
            val dao = database.downloadBatchDao()
            var changed = 0
            dao.findOpenBatches().forEach { batch ->
                if (dao.listMembers(batch.batchId).none { member -> member.stableKey in keys }) {
                    return@forEach
                }
                changed += dao.markNetworkWaitingCAS(
                    batchId = batch.batchId,
                    generation = batch.generation,
                    networkGeneration = networkGeneration,
                    expectedNetworkGeneration = batch.networkGeneration,
                    nowMs = nowMs
                )
            }
            changed
        }
    }

    internal suspend fun markBatchesNetworkWaitingImpl(
        context: Context,
        identities: Collection<DownloadBatchIdentity>,
        networkGeneration: Long,
        expectedNetworkGeneration: Long?,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val distinctIdentities = identities.distinct()
        if (distinctIdentities.isEmpty()) return 0
        return database.withTransaction {
            val dao = database.downloadBatchDao()
            distinctIdentities.sumOf { identity ->
                val batch = dao.findBatch(identity.batchId, identity.generation)
                    ?: return@sumOf 0
                if (expectedNetworkGeneration != null &&
                    batch.networkGeneration != expectedNetworkGeneration
                ) {
                    return@sumOf 0
                }
                dao.markNetworkWaitingCAS(
                    batchId = identity.batchId,
                    generation = identity.generation,
                    networkGeneration = networkGeneration,
                    expectedNetworkGeneration = batch.networkGeneration,
                    nowMs = nowMs
                )
            }
        }
    }

    internal suspend fun clearAllOpenBatchNetworkPolicyFencesImpl(
        context: Context,
        networkGeneration: Long,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        require(networkGeneration >= 0L) { "networkGeneration must not be negative" }
        return database.downloadBatchDao()
            .clearAllOpenNetworkPolicyFencesAtOrBeforeGeneration(
                networkGeneration = networkGeneration,
                nowMs = nowMs
            )
    }

    internal suspend fun allowBatchesMobileDataImpl(
        context: Context,
        identities: Collection<DownloadBatchIdentity>,
        expectedNetworkGeneration: Long,
        networkGeneration: Long,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        require(expectedNetworkGeneration >= 0L && networkGeneration >= 0L)
        val distinctIdentities = identities.distinct()
        if (distinctIdentities.isEmpty()) return 0
        return database.withTransaction {
            val dao = database.downloadBatchDao()
            // 对捕获的每个身份独立 CAS，弹窗期间已完成的批次不能挡住剩余批次
            distinctIdentities.sumOf { identity ->
                val changed = dao.allowMobileDataCAS(
                    batchId = identity.batchId,
                    generation = identity.generation,
                    expectedNetworkGeneration = expectedNetworkGeneration,
                    networkGeneration = networkGeneration,
                    nowMs = nowMs
                )
                if (changed > 0) {
                    var afterOrdinal: Int? = null
                    while (true) {
                        val members = dao.pageMembers(identity.batchId, afterOrdinal, 128)
                        if (members.isEmpty()) break
                        members.filter { it.terminalBits == DownloadBatchMemberTerminal.NONE }.forEach { member ->
                            val operationId = member.operationId ?: return@forEach
                            val header = database.downloadOperationDao().findHeader(operationId) ?: return@forEach
                            val request = access.readRequestFromHeader(database.downloadOperationDao(), header).request
                                ?: return@forEach
                            if (request.batchId == identity.batchId && request.batchGeneration == identity.generation) {
                                writes.upsertImpl(context, request.copy(requiresWifiNetwork = false), header.state, database = database)
                            }
                        }
                        afterOrdinal = members.last().ordinal
                    }
                }
                changed
            }
        }
    }

    internal suspend fun markInitialBatchMembersCompletedImpl(
        context: Context,
        identity: DownloadBatchIdentity,
        stableKeys: Collection<String>,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val keys = stableKeys.map(String::trim).filter(String::isNotBlank).distinct()
        if (keys.isEmpty()) return 0
        return database.withTransaction {
            val dao = database.downloadBatchDao()
            var updated = 0
            keys.forEach { stableKey ->
                updated += dao.markInitialMemberTerminalCAS(
                    batchId = identity.batchId,
                    stableKey = stableKey,
                    terminalBits = DownloadBatchMemberTerminal.COMPLETED,
                    fraction = 1000,
                    nowMs = nowMs
                )
            }
            dao.markCompletedIfAllMembersTerminal(
                batchId = identity.batchId,
                generation = identity.generation,
                nowMs = nowMs
            )
            updated
        }
    }
}
