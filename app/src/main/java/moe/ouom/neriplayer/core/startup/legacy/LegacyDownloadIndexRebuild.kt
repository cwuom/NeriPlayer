package moe.ouom.neriplayer.core.startup.legacy

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingState
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshOutcome

/** 旧载荷写回后重建一次下载目录，发布成功才结束升级状态 */
internal class LegacyDownloadIndexRebuild(
    private val context: Context,
    private val budget: LegacyDownloadRebuildBudget,
    private val reconcile: suspend (Context) -> ManagedLibraryRefreshOutcome,
    private val rescan: suspend (Context) -> ManagedLibraryRefreshOutcome
) {
    suspend fun run(processingState: ManagedLibraryProcessingState) {
        val operationId = requireNotNull(processingState.operationId)
        // 先记账再重建：曲库大时重建很久，用户等不及就退出，事后才记账会让每次启动都从头再来
        if (isBudgetExhausted(operationId)) {
            NPLogger.w(TAG, "Legacy download index did not publish for several launches, rebuilding without the upgrade state")
            // 别的扫描失败会把状态换成等待重试，只按操作号结束，否则横幅留着而计数已清零
            ManagedLibraryProcessingCoordinator.complete(context, operationId)
            forgetAttempts(operationId)
            // 升级状态放开后随时能换目录，reconcile 会改文件又不占目录租约，这里只能扫描；
            // 残留下载的收尾由下载模块每次启动时拿到租约再做，没做成会等下一次扫描发布
            val outcome = outcomeOrNull(rescan)
            NPLogger.i(TAG, "Legacy download index scanned in the background: outcome=${outcome?.let { it::class.simpleName }}")
            return
        }
        val outcome = try {
            outcomeOrNull(reconcile)
        } catch (error: CancellationException) {
            withContext(NonCancellable) {
                ManagedLibraryProcessingCoordinator.waitingForRetry(context, operationId, expectedState = processingState)
            }
            throw error
        }
        if (outcome !is ManagedLibraryRefreshOutcome.Published ||
            ManagedLibraryProcessingCoordinator.state.value === processingState
        ) {
            ManagedLibraryProcessingCoordinator.waitingForRetry(context, operationId, expectedState = processingState)
        } else {
            forgetAttempts(operationId)
        }
    }

    private suspend fun outcomeOrNull(
        refresh: suspend (Context) -> ManagedLibraryRefreshOutcome
    ): ManagedLibraryRefreshOutcome? = try {
        refresh(context)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        NPLogger.w(TAG, "Legacy download finalization pending", error)
        null
    }

    private suspend fun isBudgetExhausted(operationId: String): Boolean = try {
        budget.recordAttemptAndCheckExhausted(operationId)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        NPLogger.w(TAG, "Legacy download rebuild budget unavailable", error)
        false
    }

    private suspend fun forgetAttempts(operationId: String) {
        try {
            budget.forget(operationId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            NPLogger.w(TAG, "Legacy download rebuild budget cleanup pending", error)
        }
    }

    private companion object {
        const val TAG = "NERI-LegacyJsonCleanup"
    }
}
