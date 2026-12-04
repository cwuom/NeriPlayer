package moe.ouom.neriplayer.core.download.manager.batch

import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadBatchIdentity
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.manager.admission.isDownloadClearFenceActive
import moe.ouom.neriplayer.core.download.manager.state.DownloadBatchPresentationRegistry
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.entity.DownloadBatchMemberTerminal
import moe.ouom.neriplayer.data.model.download.BatchDownloadOverallProgress
import moe.ouom.neriplayer.data.model.download.BatchDownloadPresentationState
import moe.ouom.neriplayer.data.model.download.BatchDownloadTerminalState
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import kotlin.time.Duration.Companion.milliseconds

/** 空闲后先留出终态回调和共享泵交接的时间，再按持久状态收敛 */
internal const val STALLED_BATCH_SETTLEMENT_GRACE_MS = 3_000L

/** 停滞收敛只需要批次展示、仍在执行的歌曲、清空栅栏和完成后的移除调度，不直接依赖整个下载管理器 */
internal interface BatchMemberSettlementPort {
    val batchPresentations: DownloadBatchPresentationRegistry
    fun liveSongKeys(): Set<String>
    fun isClearFenceActive(context: Context): Boolean
    fun onPresentationCompleted(presentationId: Long)
}

internal class GlobalDownloadManagerBatchMemberSettlementPort(
    private val manager: GlobalDownloadManager
) : BatchMemberSettlementPort {
    override val batchPresentations: DownloadBatchPresentationRegistry
        get() = manager.batchPresentations

    override fun liveSongKeys(): Set<String> = manager.taskStore.currentTasks()
        .filter { task ->
            task.status == DownloadStatus.QUEUED ||
                task.status == DownloadStatus.DOWNLOADING ||
                task.status == DownloadStatus.WAITING_NETWORK
        }
        .mapTo(hashSetOf()) { task -> task.song.stableKey() }

    override fun isClearFenceActive(context: Context): Boolean = isDownloadClearFenceActive(context)

    override fun onPresentationCompleted(presentationId: Long) {
        manager.batchPresentation.scheduleCompletedBatchDownloadPresentationRemoval(presentationId)
    }
}

/**
 * 没有任何下载在跑、批次卡片却仍有未终态成员时，按 Room 收口
 *
 * 终态回调可能因 attempt/operation 身份不全被拒绝，这些成员不会再有执行者推进，
 * 不收口的话进度卡会一直停在未完成
 */
internal class BatchMemberStallSettlement(private val port: BatchMemberSettlementPort) {

    constructor(manager: GlobalDownloadManager) : this(GlobalDownloadManagerBatchMemberSettlementPort(manager))

    fun observe(
        scope: CoroutineScope,
        activeDownloads: Flow<Boolean>,
        batchProgress: Flow<BatchDownloadOverallProgress?>,
        context: () -> Context
    ) {
        scope.launch {
            combine(activeDownloads, batchProgress) { active, progress ->
                !active && progress?.hasPendingSongs == true
            }.distinctUntilChanged().collectLatest { stalled ->
                if (!stalled) return@collectLatest
                delay(STALLED_BATCH_SETTLEMENT_GRACE_MS.milliseconds)
                settleStalled(context())
            }
        }
    }

    /** 启动恢复展示前先收口，避免上一进程漏掉的终态把旧批次恢复成永远未完成 */
    suspend fun settleBeforeRestore(context: Context) {
        if (port.isClearFenceActive(context)) return
        try {
            val settled = DownloadExecutionRoomStore.settleOpenBatchMembersWithSettledOperations(context)
            if (settled.isNotEmpty()) {
                NPLogger.i(TAG, "启动时收敛停滞批次成员: count=${settled.size}")
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            NPLogger.w(TAG, "启动时收敛停滞批次成员失败，按原快照恢复: ${error.message}", error)
        }
    }

    /** 返回写回展示的成员数；清空期间批次由清空流程统一收敛，这里不介入 */
    suspend fun settleStalled(context: Context): Int {
        if (port.isClearFenceActive(context)) return 0
        val persisted = try {
            DownloadExecutionRoomStore.settleOpenBatchMembersWithSettledOperations(context).size
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            NPLogger.w(TAG, "收敛停滞批次成员失败，保留现有展示: ${error.message}", error)
            return 0
        }
        val applied = applyPersistedTerminals(context)
        if (persisted > 0 || applied > 0) {
            NPLogger.i(TAG, "已收敛停滞批次成员: persisted=$persisted, presented=$applied")
        }
        return applied
    }

    /** 把 Room 已有的成员终态同步到仍显示未完成的展示；正在执行的歌曲由自身回调收口 */
    private suspend fun applyPersistedTerminals(context: Context): Int {
        val liveSongKeys = port.liveSongKeys()
        var applied = 0
        port.batchPresentations.presentations.value.values.forEach { presentation ->
            val pendingKeys = presentation.memberAttemptIds.keys.filter { songKey ->
                presentation.terminalStates[songKey] == null && songKey !in liveSongKeys
            }
            if (pendingKeys.isEmpty()) return@forEach
            val persisted = readPersistedMemberTerminals(context, presentation) ?: return@forEach
            val terminals = pendingKeys.mapNotNull { songKey ->
                persisted[songKey]?.let(::batchTerminalStateForBits)?.let { state -> songKey to state }
            }.toMap()
            applied += applyPresentationTerminals(presentation.id, terminals)
        }
        return applied
    }

    private fun applyPresentationTerminals(
        presentationId: Long,
        terminals: Map<String, BatchDownloadTerminalState>
    ): Int {
        if (terminals.isEmpty()) return 0
        var applied = 0
        var becameComplete = false
        port.batchPresentations.update { presentations ->
            applied = 0
            becameComplete = false
            val presentation = presentations[presentationId] ?: return@update presentations
            // 读取 Room 期间其它回调可能已经写入终态，以当前展示为准
            val additions = terminals.filterKeys { songKey ->
                songKey in presentation.memberAttemptIds && presentation.terminalStates[songKey] == null
            }
            if (additions.isEmpty()) return@update presentations
            val updated = presentation.copy(terminalStates = presentation.terminalStates + additions)
            applied = additions.size
            becameComplete = updated.terminalStates.size == updated.memberAttemptIds.size
            presentations + (presentationId to updated)
        }
        if (becameComplete) {
            port.onPresentationCompleted(presentationId)
        }
        return applied
    }
}

private suspend fun readPersistedMemberTerminals(
    context: Context,
    presentation: BatchDownloadPresentationState
): Map<String, Int>? {
    val batchId = presentation.batchId ?: return null
    val generation = presentation.batchGeneration ?: return null
    return try {
        DownloadExecutionRoomStore.readBatchMemberTerminals(
            context = context,
            identity = DownloadBatchIdentity(batchId, generation)
        )
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        NPLogger.w(TAG, "读取批次成员终态失败，跳过本次收敛: batchId=$batchId", error)
        null
    }
}

private fun batchTerminalStateForBits(terminalBits: Int): BatchDownloadTerminalState? {
    return when (terminalBits) {
        DownloadBatchMemberTerminal.COMPLETED -> BatchDownloadTerminalState.COMPLETED
        DownloadBatchMemberTerminal.FAILED -> BatchDownloadTerminalState.FAILED
        DownloadBatchMemberTerminal.CANCELLED -> BatchDownloadTerminalState.CANCELLED
        else -> null
    }
}
