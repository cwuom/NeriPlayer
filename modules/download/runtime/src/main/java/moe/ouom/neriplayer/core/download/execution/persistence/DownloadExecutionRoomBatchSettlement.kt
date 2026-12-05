package moe.ouom.neriplayer.core.download.execution.persistence

import android.content.Context
import androidx.room.withTransaction
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchEntity
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberEntity
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberTerminal
import moe.ouom.neriplayer.data.model.download.execution.METADATA_ACTION_REQUIRED_OPERATION_STATE
import moe.ouom.neriplayer.data.model.stableKey

/** 批次成员的持久终态，[terminalBits] 取 [DownloadBatchMemberTerminal] 中的非 NONE 值 */
internal data class DownloadBatchMemberSettlement(
    val identity: DownloadBatchIdentity,
    val stableKey: String,
    val terminalBits: Int
)

/**
 * operation 已停在任何执行路径都不会再推进的状态时，返回成员应收口的终态
 *
 * 仍可能被共享泵、宿主或收尾恢复推进的状态返回 NONE，保持原样
 */
internal fun batchMemberTerminalForOperationState(operationState: String?): Int {
    return when (operationState) {
        // 被裁剪的 operation 不再有执行者，只能按失败收口
        null -> DownloadBatchMemberTerminal.FAILED
        "COMPLETED" -> DownloadBatchMemberTerminal.COMPLETED
        "CANCELLED" -> DownloadBatchMemberTerminal.CANCELLED
        "INVALID", METADATA_ACTION_REQUIRED_OPERATION_STATE -> DownloadBatchMemberTerminal.FAILED
        else -> DownloadBatchMemberTerminal.NONE
    }
}

private suspend fun settleBatchMembersInTransaction(
    database: NeriUserDataDatabase,
    batch: DownloadBatchEntity,
    nowMs: Long
): List<DownloadBatchMemberSettlement> {
    val batchDao = database.downloadBatchDao()
    val operationDao = database.downloadOperationDao()
    val identity = DownloadBatchIdentity(batch.batchId, batch.generation)
    val settled = batchDao.listMembers(batch.batchId)
        .filter { member -> member.terminalBits == DownloadBatchMemberTerminal.NONE }
        .mapNotNull { member ->
            val operationId = member.operationId ?: return@mapNotNull null
            val terminalBits = batchMemberTerminalForOperationState(
                operationDao.findState(operationId)
            )
            if (terminalBits == DownloadBatchMemberTerminal.NONE) return@mapNotNull null
            val changed = batchDao.markMemberTerminalCAS(
                batchId = batch.batchId,
                stableKey = member.stableKey,
                operationId = operationId,
                attemptId = member.attemptId,
                terminalBits = terminalBits,
                fraction = settledFractionMilli(member, terminalBits),
                nowMs = nowMs
            )
            DownloadBatchMemberSettlement(identity, member.stableKey, terminalBits)
                .takeIf { changed > 0 }
        }
    if (settled.isNotEmpty()) {
        batchDao.markCompletedIfAllMembersTerminal(batch.batchId, batch.generation, nowMs)
    }
    return settled
}

private fun settledFractionMilli(member: DownloadBatchMemberEntity, terminalBits: Int): Int {
    return if (terminalBits == DownloadBatchMemberTerminal.COMPLETED) 1000 else member.maxFractionMilli
}

internal class DownloadExecutionRoomBatchSettlement {
    /**
     * 终态回调可能因 attempt/operation 身份不全被拒绝，成员会一直停在未完成
     * 这里按成员自己绑定的 operation 状态补写终态，CAS 仍拒绝已被其它回调收口的行
     */
    internal suspend fun settleOpenBatchMembersWithSettledOperationsImpl(
        context: Context,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
        nowMs: Long = System.currentTimeMillis()
    ): List<DownloadBatchMemberSettlement> {
        return database.withTransaction {
            database.downloadBatchDao().findOpenBatches().flatMap { batch ->
                settleBatchMembersInTransaction(database, batch, nowMs)
            }
        }
    }

    /** 读取指定批次已经持久化的成员终态；批次已不存在时返回 null，调用方不应据此改写展示 */
    internal suspend fun readBatchMemberTerminalsImpl(
        context: Context,
        identity: DownloadBatchIdentity,
        database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context)
    ): Map<String, Int>? {
        return database.withTransaction {
            val batchDao = database.downloadBatchDao()
            batchDao.findBatch(identity.batchId, identity.generation) ?: return@withTransaction null
            batchDao.listMembers(identity.batchId)
                .filter { member -> member.terminalBits != DownloadBatchMemberTerminal.NONE }
                .associate { member -> member.stableKey to member.terminalBits }
        }
    }
}
