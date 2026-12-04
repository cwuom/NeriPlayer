package moe.ouom.neriplayer.core.download.manager.batch

import android.content.Context
import moe.ouom.neriplayer.core.download.DownloadClearSettlement
import moe.ouom.neriplayer.core.download.admission.DownloadAdmissionGate
import moe.ouom.neriplayer.core.download.admission.DownloadClearVisibility
import moe.ouom.neriplayer.core.download.execution.clear.PersistentDownloadClearProgressStore
import moe.ouom.neriplayer.core.download.manager.state.DownloadClearState
import moe.ouom.neriplayer.core.download.policy.shouldPersistDownloadClearProgress

internal const val DOWNLOAD_CLEAR_PROGRESS_UPDATE_INTERVAL_MS = 100L
internal const val DOWNLOAD_CLEAR_PROGRESS_UPDATE_BATCH_SIZE = 8
internal const val DOWNLOAD_CLEAR_PROGRESS_PERSIST_INTERVAL_MS = 500L
internal const val DOWNLOAD_CLEAR_PROGRESS_PERSIST_BATCH_SIZE = 32

internal fun clearPersistedDownloadClearProgress(context: Context) {
    PersistentDownloadClearProgressStore.clear(context)
}

internal class DownloadClearProgress(
    private val downloadClear: DownloadClearState<DownloadClearSettlement>,
    private val applicationContext: () -> Context
) {
    fun persistDownloadClearProgress(
        context: Context,
        token: DownloadAdmissionGate.ClearToken
    ) {
        if (!token.ownsClear) return
        downloadClear.visibility.progress.value?.let { progress ->
            PersistentDownloadClearProgressStore.save(context, progress)
        }
    }

    fun restoreDownloadClearProgress(
        context: Context,
        token: DownloadAdmissionGate.ClearToken
    ) {
        if (!token.ownsClear) return
        PersistentDownloadClearProgressStore.read(context)?.let { progress ->
            downloadClear.visibility.restore(token, progress)
        }
    }

    fun createDownloadClearProgressReporter(
        token: DownloadAdmissionGate.ClearToken,
        affectedItemCount: Int
    ): (Int, Int) -> Unit {
        val progressLock = Any()
        var lastReportedItems = -1
        var lastReportedAtMs = 0L
        var lastPersistedItems = -1
        var lastPersistedAtMs = Long.MIN_VALUE
        return { completedItems, totalItems ->
            val normalizedTotal = totalItems.coerceAtLeast(0)
            val normalizedCompleted = completedItems
                .coerceAtLeast(0)
                .let { completed ->
                    if (normalizedTotal > 0) {
                        completed.coerceAtMost(normalizedTotal)
                    } else {
                        completed
                    }
                }
            val nowMs = System.currentTimeMillis()
            synchronized(progressLock) {
                val shouldReport = lastReportedItems < 0 ||
                        normalizedTotal in 1..normalizedCompleted ||
                    normalizedCompleted - lastReportedItems >=
                        DOWNLOAD_CLEAR_PROGRESS_UPDATE_BATCH_SIZE ||
                    nowMs - lastReportedAtMs >= DOWNLOAD_CLEAR_PROGRESS_UPDATE_INTERVAL_MS
                if (!shouldReport) {
                    return@synchronized
                }
                lastReportedItems = normalizedCompleted
                lastReportedAtMs = nowMs
                downloadClear.visibility.update(
                    token = token,
                    phase = DownloadClearVisibility.ClearPhase.CLEANING,
                    completedSteps = 2,
                    affectedItemCount = affectedItemCount,
                    completedItemCount = normalizedCompleted,
                    totalItemCount = normalizedTotal
                )
                if (shouldPersistDownloadClearProgress(
                        completedItemCount = normalizedCompleted,
                        totalItemCount = normalizedTotal,
                        lastPersistedItemCount = lastPersistedItems,
                        nowMs = nowMs,
                        lastPersistedAtMs = lastPersistedAtMs,
                        minIntervalMs = DOWNLOAD_CLEAR_PROGRESS_PERSIST_INTERVAL_MS,
                        batchSize = DOWNLOAD_CLEAR_PROGRESS_PERSIST_BATCH_SIZE
                    )
                ) {
                    persistDownloadClearProgress(
                        context = applicationContext(),
                        token = token
                    )
                    lastPersistedItems = normalizedCompleted
                    lastPersistedAtMs = nowMs
                }
            }
        }
    }

    fun updateDownloadClearSettlementProgress(
        context: Context,
        token: DownloadAdmissionGate.ClearToken,
        affectedItemCount: Int,
        settlement: DownloadClearSettlement
    ) {
        val previousProgress = downloadClear.visibility.progress.value
        val totalItems = maxOf(
            previousProgress?.totalItemCount ?: 0,
            affectedItemCount,
            1
        )
        val residualSongKeys = buildSet {
            addAll(settlement.activeSongKeys)
            addAll(settlement.residualWorkingSongKeys)
            addAll(settlement.residualPendingArtifactSongKeys)
        }
        val remainingItems = maxOf(
            settlement.residualPendingArtifactCount,
            residualSongKeys.size + settlement.activeOperationIds.size +
                if (settlement.batchJobsSettled) 0 else 1
        ).coerceAtMost(totalItems)
        downloadClear.visibility.update(
            token = token,
            phase = DownloadClearVisibility.ClearPhase.CLEANING,
            completedSteps = 2,
            affectedItemCount = affectedItemCount,
            completedItemCount = (totalItems - remainingItems).coerceAtLeast(0),
            totalItemCount = totalItems
        )
        persistDownloadClearProgress(context, token)
    }
}
