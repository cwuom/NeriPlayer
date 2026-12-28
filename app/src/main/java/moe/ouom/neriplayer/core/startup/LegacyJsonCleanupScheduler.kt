package moe.ouom.neriplayer.core.startup

import moe.ouom.neriplayer.core.download.integration.legacy.DownloadLegacyStorageAccess
import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingCoordinator
import moe.ouom.neriplayer.core.download.processing.ManagedLibraryProcessingBusyException
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingPhase
import moe.ouom.neriplayer.data.model.download.ManagedLibraryProcessingReason
import moe.ouom.neriplayer.data.model.download.ManagedLibraryRefreshOutcome
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.startup.legacy.LegacyDownloadRebuildBudget
import moe.ouom.neriplayer.core.startup.legacy.LegacyDownloadUpgradeCoordinator
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.core.startup.legacy.LegacyDownloadUpgradeResult
import moe.ouom.neriplayer.core.startup.legacy.LegacyDownloadUpgradeRowStatus
import moe.ouom.neriplayer.core.startup.legacy.LegacyJsonCleanupCoordinator
import moe.ouom.neriplayer.core.startup.legacy.LegacyJsonCleanupResult
import moe.ouom.neriplayer.core.startup.legacy.LegacyJsonCleanupStatus
import kotlin.time.Duration.Companion.milliseconds

internal object LegacyJsonCleanupScheduler {
    private const val TAG = "NERI-LegacyJsonCleanup"
    private val running = AtomicBoolean(false)
    private val quarantineRecoveryRunning = AtomicBoolean(false)
    private val pendingReason = AtomicReference<String?>(null)
    private val downloadUpgradeMutex = Mutex()
    private val retryDelaysMs = longArrayOf(
        0L,
        1_500L,
        3_000L,
        5_000L,
        8_000L,
        13_000L
    )

    fun schedule(context: Context, reason: String) {
        val appContext = context.applicationContext
        if (!running.compareAndSet(false, true)) {
            pendingReason.set(reason)
            return
        }

        AppContainer.launchBackgroundIo {
            try {
                var lastUpgradeResult: LegacyDownloadUpgradeResult? = null
                var lastResult: LegacyJsonCleanupResult? = null
                val upgradeGate = LegacyDownloadUpgradeDrainGate()
                for (attemptIndex in retryDelaysMs.indices) {
                    if (attemptIndex > 0) {
                        delay((retryDelaysMs[attemptIndex]).milliseconds)
                    }

                    if (upgradeGate.shouldAttempt()) {
                        lastUpgradeResult = try {
                            runDownloadUpgradeOnce(appContext)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Throwable) {
                            NPLogger.w(TAG, "Legacy download upgrade pending: attempt=${attemptIndex + 1}/${retryDelaysMs.size}", error)
                            null
                        }
                        upgradeGate.recordResult(lastUpgradeResult)
                        lastUpgradeResult?.takeIf { it.tableFound }?.let { NPLogger.i(TAG, describeUpgradeResult(reason, it)) }
                    }
                    val processingState = ManagedLibraryProcessingCoordinator.state.value
                    if (processingState.reason == ManagedLibraryProcessingReason.LEGACY_DATABASE_UPGRADE &&
                        processingState.phase == ManagedLibraryProcessingPhase.REBUILDING_INDEX
                    ) {
                        val operationId = requireNotNull(processingState.operationId)
                        val refreshOutcome = try {
                            GlobalDownloadManager.reconcileMaterializedLegacyDownloads(appContext)
                        } catch (error: CancellationException) {
                            withContext(NonCancellable) {
                                ManagedLibraryProcessingCoordinator.waitingForRetry(
                                    appContext, operationId,
                                    expectedState = processingState
                                )
                            }
                            throw error
                        } catch (error: Throwable) {
                            NPLogger.w(TAG, "Legacy download finalization pending", error)
                            null
                        }
                        if (refreshOutcome !is ManagedLibraryRefreshOutcome.Published ||
                            ManagedLibraryProcessingCoordinator.state.value === processingState
                        ) {
                            if (isRebuildBudgetExhausted(appContext, operationId)) {
                                NPLogger.w(
                                    TAG,
                                    "Legacy download index did not publish for several launches, " +
                                        "finishing upgrade: outcome=$refreshOutcome"
                                )
                                ManagedLibraryProcessingCoordinator.complete(
                                    appContext, operationId,
                                    expectedState = processingState
                                )
                                forgetRebuildFailures(appContext, operationId)
                            } else {
                                ManagedLibraryProcessingCoordinator.waitingForRetry(
                                    appContext, operationId,
                                    expectedState = processingState
                                )
                            }
                        } else {
                            forgetRebuildFailures(appContext, operationId)
                        }
                    }
                    val upgradeFinished = lastUpgradeResult?.isSettled == true &&
                        ManagedLibraryProcessingCoordinator.state.value.reason !=
                        ManagedLibraryProcessingReason.LEGACY_DATABASE_UPGRADE
                    val queueBootstrapSucceeded = runCatching {
                        DownloadLegacyStorageAccess.bootstrapLegacyQueues(appContext)
                        true
                    }.onFailure { error ->
                        NPLogger.w(TAG, "Legacy download queue bootstrap pending", error)
                    }.getOrDefault(false)
                    if (queueBootstrapSucceeded) {
                        GlobalDownloadManager.wakeDownloadExecutionPumpAfterLegacyQueueBootstrap(
                            appContext
                        )
                    }
                    val coordinator = storageStepOrNull { LegacyJsonCleanupCoordinator(appContext) } ?: continue
                    val plan = storageStepOrNull { coordinator.buildPlan() } ?: continue
                    if (plan.targets.none { it.exists }) {
                        if (upgradeFinished) {
                            return@launchBackgroundIo
                        }
                        continue
                    }

                    lastResult = storageStepOrNull { coordinator.execute(plan, confirmed = true) } ?: continue
                    if (
                        lastResult.status == LegacyJsonCleanupStatus.COMPLETED &&
                        upgradeFinished
                    ) {
                        NPLogger.d(
                            TAG,
                            "Legacy JSON cleanup completed: reason=$reason, " +
                                "deleted=${lastResult.deletedFiles.size}"
                        )
                        return@launchBackgroundIo
                    }
                    if (
                        lastResult.status != LegacyJsonCleanupStatus.PARTIAL_FAILURE &&
                        lastUpgradeResult?.isUserClearSuppressed == true && upgradeFinished &&
                        plan.isBlockedOnlyByUserClearedDownloadQueues
                    ) {
                        return@launchBackgroundIo
                    }
                }

                lastUpgradeResult?.takeUnless(LegacyDownloadUpgradeResult::isSettled)?.let { result ->
                    NPLogger.w(
                        TAG,
                        "Legacy download upgrade pending: rows=${result.rowsPending}, " +
                            "completed=${result.rowsCompleted}, " +
                            "payloadTableCleaned=${result.temporaryTableCleaned}, " +
                            "legacyTablesCleaned=${result.legacyProjectionTablesCleaned}, " +
                            "statuses=${result.rowResults.groupingBy { it.status }.eachCount()}, " +
                            "failures=${describePendingLegacyRows(result)}"
                    )
                }
                ManagedLibraryProcessingCoordinator.state.value
                    .takeIf { state -> state.reason == ManagedLibraryProcessingReason.LEGACY_DATABASE_UPGRADE }
                    ?.let { state ->
                        NPLogger.w(
                            TAG,
                            "Legacy download upgrade still waiting: phase=${state.phase}, " +
                                "processed=${state.processed}/${state.total}"
                        )
                    }
                lastResult?.let { result ->
                    NPLogger.d(
                        TAG,
                        "Legacy JSON cleanup pending: reason=$reason, status=${result.status}, " +
                            "deleted=${result.deletedFiles.size}, " +
                            "blocked=${result.blockedFiles}, failed=${result.failedFiles}"
                    )
                }
            } finally {
                running.set(false)
                pendingReason.getAndSet(null)?.let { nextReason ->
                    schedule(appContext, nextReason)
                }
            }
        }
    }

    /**
     * 数据库打不开或者读写失败时返回 null，留到下一次再清理
     *
     * 后台协程里的异常没有别人接，磁盘写满或者数据库读不了时会让应用在启动时闪退
     */
    internal suspend fun <T : Any> storageStepOrNull(step: suspend () -> T): T? = try {
        step()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        NPLogger.w(TAG, "Legacy JSON cleanup step pending", error)
        null
    }

    private fun describeUpgradeResult(reason: String, result: LegacyDownloadUpgradeResult): String =
        "Legacy download upgrade attempt: reason=$reason, seen=${result.rowsSeen}, completed=${result.rowsCompleted}, " +
            "pending=${result.rowsPending}, quarantined=${result.rowsQuarantined}, " +
            "userCleared=${result.rowsSuppressedByUserClear}, settled=${result.isSettled}"

    internal fun describePendingLegacyRows(result: LegacyDownloadUpgradeResult, limit: Int = 5): String =
        result.rowResults.asSequence()
            .filter { row ->
                row.status != LegacyDownloadUpgradeRowStatus.COMPLETED &&
                    row.status != LegacyDownloadUpgradeRowStatus.QUARANTINED &&
                    row.status != LegacyDownloadUpgradeRowStatus.QUEUE_IMPORT_SUPPRESSED
            }
            .take(limit)
            .joinToString(prefix = "[", postfix = "]") { row -> "${row.stableKey}=${row.status}:${row.detail}" }

    private suspend fun isRebuildBudgetExhausted(context: Context, operationId: String): Boolean =
        try {
            LegacyDownloadRebuildBudget(NeriUserDataDatabase.getInstance(context).syncMetadataDao())
                .recordFailureAndCheckExhausted(operationId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            NPLogger.w(TAG, "Legacy download rebuild budget unavailable", error)
            false
        }

    private suspend fun forgetRebuildFailures(context: Context, operationId: String) {
        try {
            LegacyDownloadRebuildBudget(NeriUserDataDatabase.getInstance(context).syncMetadataDao())
                .forget(operationId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            NPLogger.w(TAG, "Legacy download rebuild budget cleanup pending", error)
        }
    }

    fun scheduleQuarantineRecovery(context: Context) {
        if (!quarantineRecoveryRunning.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        AppContainer.launchBackgroundIo {
            try {
                val restored = downloadUpgradeMutex.withLock {
                    val snapshot = ManagedDownloadStorage.buildDownloadLibrarySnapshot(appContext)
                    LegacyDownloadUpgradeCoordinator(appContext)
                        .requeueResolvableQuarantinedRows(snapshot)
                }
                if (restored > 0) {
                    NPLogger.d(TAG, "恢复可验证的旧下载隔离载荷: rows=$restored")
                    schedule(appContext, "published-download-quarantine-recovery")
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                NPLogger.w(TAG, "旧下载隔离载荷恢复待重试", error)
            } finally {
                quarantineRecoveryRunning.set(false)
            }
        }
    }

    suspend fun runDownloadUpgradeOnce(
        context: Context,
        coordinator: LegacyDownloadUpgradeCoordinator =
            LegacyDownloadUpgradeCoordinator(context.applicationContext)
    ): LegacyDownloadUpgradeResult {
        val appContext = context.applicationContext
        return downloadUpgradeMutex.withLock {
            val restoredState = ManagedLibraryProcessingCoordinator.restore(appContext)
            val operationId = ManagedLibraryProcessingCoordinator.tryBeginExclusive(
                context = appContext,
                reason = ManagedLibraryProcessingReason.LEGACY_DATABASE_UPGRADE,
                phase = ManagedLibraryProcessingPhase.UPGRADING_DATABASE,
                resumeWaitingOperation = true
            ) ?: throw ManagedLibraryProcessingBusyException(
                ManagedLibraryProcessingCoordinator.state.value.reason
            )
            try {
                coordinator.execute { processed, total ->
                    ManagedLibraryProcessingCoordinator.updateProgress(
                        context = appContext,
                        operationId = operationId,
                        processed = processed,
                        total = total
                    )
                }.also { result ->
                        if (result.isSettled) {
                            if (result.rowsCompleted > 0 ||
                                restoredState.reason == ManagedLibraryProcessingReason.LEGACY_DATABASE_UPGRADE
                            ) {
                                // 前一轮可能已经写入 sidecar，恢复旧等待态仍需验证目录发布
                                ManagedLibraryProcessingCoordinator.advancePhase(
                                    context = appContext,
                                    operationId = operationId,
                                    phase = ManagedLibraryProcessingPhase.REBUILDING_INDEX
                                )
                            } else {
                                ManagedLibraryProcessingCoordinator.complete(
                                    appContext,
                                    operationId
                                )
                            }
                        } else {
                            ManagedLibraryProcessingCoordinator.waitingForRetry(
                                appContext,
                                operationId
                            )
                        }
                    }
            } catch (error: CancellationException) {
                withContext(NonCancellable) {
                    runCatching {
                        ManagedLibraryProcessingCoordinator.waitingForRetry(
                            appContext,
                            operationId
                        )
                    }
                }
                throw error
            } catch (error: Throwable) {
                runCatching {
                    ManagedLibraryProcessingCoordinator.waitingForRetry(
                        appContext,
                        operationId
                    )
                }
                throw error
            }
        }
    }
}

internal class LegacyDownloadUpgradeDrainGate {
    private var settled = false

    fun shouldAttempt(): Boolean = !settled

    fun recordResult(result: LegacyDownloadUpgradeResult?) {
        if (result?.isSettled == true) settled = true
    }
}
