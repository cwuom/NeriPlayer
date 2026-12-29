package moe.ouom.neriplayer.ui.screen.download

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.ui.screen.download/DownloadProgressScreen
 * Updated: 2026/3/23
 */

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.core.download.presentation.progress.DownloadProgressReadAccess
import moe.ouom.neriplayer.data.identity.stableKey
import android.content.Context
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.component.control.TextButton
import moe.ouom.neriplayer.ui.component.control.IconButton
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import moe.ouom.neriplayer.ui.component.overlay.DialogActionTextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.core.download.admission.DownloadClearVisibility
import moe.ouom.neriplayer.core.download.presentation.ExplicitDownloadResumeCandidate
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.presentation.batchDownloadProgressForDisplay
import moe.ouom.neriplayer.core.download.presentation.visibleDownloadProgressTasks
import moe.ouom.neriplayer.core.download.presentation.visibleExplicitResumeCandidates
import moe.ouom.neriplayer.core.download.presentation.visibleFailedDownloadTasks
import moe.ouom.neriplayer.data.model.download.DownloadExecutionSchedule
import moe.ouom.neriplayer.core.download.execution.recovery.loadExplicitDownloadResumeCandidates
import moe.ouom.neriplayer.core.download.execution.recovery.resumeExplicitDownload
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.navigation.LocalMiniPlayerHeight
import moe.ouom.neriplayer.ui.navigation.scrollToTopForReselect
import moe.ouom.neriplayer.ui.navigation.scrollToTopOnTitleBarTap
import moe.ouom.neriplayer.ui.haptic.performHapticFeedback
import kotlin.time.Duration.Companion.milliseconds
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

private const val INITIAL_DOWNLOAD_PROGRESS_PROBE_ATTEMPTS = 3
private const val INITIAL_DOWNLOAD_PROGRESS_PROBE_DELAY_MS = 250L
private const val DOWNLOAD_PROGRESS_BOOTSTRAP_RECHECK_INITIAL_DELAY_MS = 750L
private const val DOWNLOAD_PROGRESS_BOOTSTRAP_RECHECK_MAX_DELAY_MS = 5_000L

internal val DOWNLOAD_PROGRESS_DURABLE_PENDING_OPERATION_STATES =
    DownloadProgressReadAccess.reusableOperationStates + listOf(
        "RUNNING",
        "COMMITTING",
        "CORE_COMMITTED",
        "ASSETS_ENRICHING",
        "DEGRADED_COMPLETE",
        DownloadProgressReadAccess.WAITING_STORAGE_MUTATION_STATE
    )

internal data class DownloadProgressBootstrapState(
    val durablePendingSongKeys: Set<String> = emptySet(),
    val explicitResumeCandidates: List<ExplicitDownloadResumeCandidate> = emptyList(),
    val clearFenceActive: Boolean = false,
    val clearProgress: DownloadClearVisibility.ClearProgress? = null
)

internal enum class DownloadProgressPagePresentation {
    LOADING,
    UNAVAILABLE,
    EMPTY,
    CLEARING,
    CONTENT
}

internal enum class DownloadProgressInitialProbeState {
    LOADING,
    RESOLVED,
    UNAVAILABLE
}

/** 只有物理清理和记录整理都完成后才结束清空展示 */
internal fun isLogicalDownloadTaskClearComplete(
    progress: DownloadClearVisibility.ClearProgress?
): Boolean {
    if (progress == null || progress.phase != DownloadClearVisibility.ClearPhase.PURGING) {
        return false
    }
    if (progress.totalSteps <= 0 || progress.completedSteps < progress.totalSteps) {
        return false
    }
    if (progress.failedItemCount > 0) {
        return false
    }
    val totalItems = progress.totalItemCount.coerceAtLeast(0)
    val completedItems = progress.completedItemCount.coerceAtLeast(0)
    return totalItems == 0 || completedItems >= totalItems
}

internal fun isEffectiveDownloadClearInProgress(
    clearFenceActive: Boolean,
    progress: DownloadClearVisibility.ClearProgress?
): Boolean = clearFenceActive && !isLogicalDownloadTaskClearComplete(progress)

/** keeps background cleanup visible without blocking a new task generation */
internal fun shouldShowDownloadClearProgressCard(
    clearFenceActive: Boolean,
    progress: DownloadClearVisibility.ClearProgress?
): Boolean {
    return clearFenceActive && progress != null
}

/** keeps the task count visible while clear presentation removes its task cards */
internal fun resolveDownloadClearPresentationProgress(
    progress: DownloadClearVisibility.ClearProgress?,
    taskCountHint: Int
): DownloadClearVisibility.ClearProgress? {
    return progress?.copy(
        affectedItemCount = maxOf(
            progress.affectedItemCount,
            taskCountHint.coerceAtLeast(0)
        )
    )
}

/** durable fence 先于进度文件恢复时，仍以已知任务数建立可见高水位 */
internal fun resolveDownloadClearProgressOrFallback(
    progress: DownloadClearVisibility.ClearProgress?,
    clearFenceActive: Boolean,
    fallbackItemCount: Int
): DownloadClearVisibility.ClearProgress? {
    val normalizedFallback = fallbackItemCount.coerceAtLeast(0)
    if (progress != null) {
        return progress.copy(
            affectedItemCount = maxOf(progress.affectedItemCount, normalizedFallback)
        )
    }
    if (!clearFenceActive) return null
    return DownloadClearVisibility.ClearProgress(
        phase = DownloadClearVisibility.ClearPhase.PREPARING,
        completedSteps = 0,
        totalSteps = 4,
        affectedItemCount = normalizedFallback,
        totalItemCount = 0
    )
}

internal fun shouldPrioritizeDownloadBackgroundCleanup(
    logicalClearComplete: Boolean,
    hasVisibleTasks: Boolean,
    pendingTaskCount: Int
): Boolean {
    return logicalClearComplete && !hasVisibleTasks && pendingTaskCount <= 0
}

internal fun resolveDownloadProgressPagePresentation(
    initialProbeState: DownloadProgressInitialProbeState,
    hasVisibleContent: Boolean,
    hasKnownPendingTasks: Boolean,
    isClearing: Boolean,
    isClearPresentationCleared: Boolean
): DownloadProgressPagePresentation {
    // 清空期间已切换到新 generation 的任务仍需保留可见卡片
    if (isClearing && !hasVisibleContent) {
        return DownloadProgressPagePresentation.CLEARING
    }
    if (hasVisibleContent || hasKnownPendingTasks) {
        return DownloadProgressPagePresentation.CONTENT
    }
    if (isClearing) {
        return DownloadProgressPagePresentation.CLEARING
    }
    if (isClearPresentationCleared) {
        return DownloadProgressPagePresentation.EMPTY
    }
    return when (initialProbeState) {
        DownloadProgressInitialProbeState.LOADING -> DownloadProgressPagePresentation.LOADING
        DownloadProgressInitialProbeState.RESOLVED -> DownloadProgressPagePresentation.EMPTY
        DownloadProgressInitialProbeState.UNAVAILABLE -> DownloadProgressPagePresentation.UNAVAILABLE
    }
}

internal fun shouldRecheckDownloadProgressBootstrap(
    initialProbeState: DownloadProgressInitialProbeState,
    clearFenceActive: Boolean,
    hasUnhydratedDurableTasks: Boolean,
    isClearing: Boolean,
    isClearPresentationCleared: Boolean
): Boolean {
    if (isClearing) return false
    if (clearFenceActive) return true
    if (isClearPresentationCleared) return false
    return initialProbeState == DownloadProgressInitialProbeState.UNAVAILABLE ||
        hasUnhydratedDurableTasks
}

/** refreshes the durable fallback after in-memory task rows have already settled */
internal fun hasUnhydratedDurableDownloadTasks(
    activeSongKeys: Set<String>,
    durablePendingSongKeys: Set<String>,
    explicitResumeSongKeys: Set<String>
): Boolean {
    val unhydratedSongKeys = durablePendingSongKeys - explicitResumeSongKeys - activeSongKeys
    return unhydratedSongKeys.isNotEmpty()
}

internal fun shouldShowPendingDownloadSummary(
    pendingTaskCount: Int,
    visibleTaskCount: Int
): Boolean = pendingTaskCount > 0 && visibleTaskCount == 0

private sealed interface DownloadProgressBootstrapProbeResult {
    data class Resolved(val state: DownloadProgressBootstrapState) :
        DownloadProgressBootstrapProbeResult

    data object Unavailable : DownloadProgressBootstrapProbeResult
}

private suspend fun loadDownloadProgressBootstrapState(
    context: Context,
    activeSongKeys: Set<String>,
    retryEmptyResult: Boolean = true
): DownloadProgressBootstrapProbeResult {
    var lastSuccessfulState: DownloadProgressBootstrapState? = null
    repeat(INITIAL_DOWNLOAD_PROGRESS_PROBE_ATTEMPTS) { attempt ->
        val state = try {
            readDownloadProgressBootstrapState(context, activeSongKeys)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            NPLogger.fallback("DownloadProgress", "Read download bootstrap state failed: attempt=${attempt + 1}", error)
            null
        }
        if (state != null) {
            lastSuccessfulState = state
            if (
                !retryEmptyResult || state.clearFenceActive ||
                    state.durablePendingSongKeys.isNotEmpty() ||
                    state.explicitResumeCandidates.isNotEmpty()
            ) {
                return DownloadProgressBootstrapProbeResult.Resolved(state)
            }
        }
        if (attempt < INITIAL_DOWNLOAD_PROGRESS_PROBE_ATTEMPTS - 1) {
            delay(INITIAL_DOWNLOAD_PROGRESS_PROBE_DELAY_MS.milliseconds)
        }
    }
    return lastSuccessfulState?.let(DownloadProgressBootstrapProbeResult::Resolved)
        ?: DownloadProgressBootstrapProbeResult.Unavailable
}

internal suspend fun readDurablePendingDownloadSongKeys(
    context: Context,
    database: NeriUserDataDatabase = NeriUserDataDatabase.getInstance(context),
    activeSongKeys: Set<String> = emptySet()
): Set<String> {
    val durablePendingSongKeys = linkedSetOf<String>()
    val resumableDownloads = ManagedDownloadStorage.listPendingResumableDownloads(context)
    val operationHeaders = DownloadProgressReadAccess.readOperationHeaders(
        context = context,
        operationIds = resumableDownloads.mapNotNull { it.operationId },
        database = database
    )
    resumableDownloads.forEach { entry ->
        val operation = entry.operationId?.trim()?.let(operationHeaders::get)
        // 没有 Room 身份的旧断点仍需恢复，已有取消凭据的文件只等待后台清理
        if (operation == null || !operation.stopRequestedByUser &&
            operation.state in DOWNLOAD_PROGRESS_DURABLE_PENDING_OPERATION_STATES
        ) {
            durablePendingSongKeys += entry.song.stableKey()
        }
    }
    durablePendingSongKeys += DownloadProgressReadAccess.listPendingSongKeys(
        context = context,
        states = DOWNLOAD_PROGRESS_DURABLE_PENDING_OPERATION_STATES,
        activeSongKeys = activeSongKeys,
        database = database
    )
    return durablePendingSongKeys
}

private suspend fun readDownloadProgressBootstrapState(
    context: Context,
    activeSongKeys: Set<String>
): DownloadProgressBootstrapState = withContext(Dispatchers.IO) {
    val appContext = context.applicationContext
    if (DownloadProgressReadAccess.isTaskProgressClearActive(appContext)) {
        return@withContext DownloadProgressBootstrapState(
            clearFenceActive = true,
            clearProgress = DownloadProgressReadAccess.readClearProgress(appContext)
        )
    }
    val durablePendingSongKeys = readDurablePendingDownloadSongKeys(appContext, activeSongKeys = activeSongKeys)

    if (DownloadProgressReadAccess.isTaskProgressClearActive(appContext)) {
        return@withContext DownloadProgressBootstrapState(
            clearFenceActive = true,
            clearProgress = DownloadProgressReadAccess.readClearProgress(appContext)
        )
    }

    DownloadProgressBootstrapState(
        durablePendingSongKeys = durablePendingSongKeys,
        explicitResumeCandidates = loadExplicitDownloadResumeCandidates(appContext, activeSongKeys)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadProgressScreen(
    onBack: () -> Unit,
    listState: LazyListState
) {
    val context = LocalContext.current
    val coroutineScope = rememberStorageSafeScope()
    val batchDownloadProgress by GlobalDownloadManager.batchDownloadProgressFlow
        .collectAsStateWithLifecycle()
    val downloadTasks by GlobalDownloadManager.downloadTasks.collectAsStateWithLifecycle()
    // 终态可能晚于卡片状态写入，直接观察持久队列，避免空页面仍显示旧计数
    val durablePendingOperations by remember(context) {
        NeriUserDataDatabase.getInstance(context.applicationContext)
            .downloadOperationDao()
            .observePendingIdentities(DOWNLOAD_PROGRESS_DURABLE_PENDING_OPERATION_STATES)
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val isClearingDownloadTasks by GlobalDownloadManager.isClearingDownloadTasks
        .collectAsStateWithLifecycle()
    val isDownloadTaskClearPresentationActive by
        GlobalDownloadManager.isDownloadTaskClearPresentationActive
            .collectAsStateWithLifecycle()
    val isDownloadTaskClearPresentationCleared by
        GlobalDownloadManager.isDownloadTaskClearPresentationCleared
            .collectAsStateWithLifecycle()
    val downloadClearProgress by GlobalDownloadManager.downloadClearProgress
        .collectAsStateWithLifecycle()
    var bootstrapProbeResult by remember(context) {
        mutableStateOf<DownloadProgressBootstrapProbeResult?>(null)
    }
    var explicitResumeCandidates by remember {
        mutableStateOf<List<ExplicitDownloadResumeCandidate>>(emptyList())
    }
    var clearTriggeredFromScreen by remember { mutableStateOf(false) }
    var clearTaskCountHint by remember { mutableIntStateOf(0) }
    var clearTaskCountHighWater by remember { mutableIntStateOf(0) }
    val taskPresenceKey = remember(downloadTasks) {
        downloadTasks
            .filter { task ->
                task.status == DownloadStatus.QUEUED ||
                    task.status == DownloadStatus.DOWNLOADING ||
                    task.status == DownloadStatus.WAITING_NETWORK
            }
            .map { task -> task.song.stableKey() }
            .toSet()
    }
    LaunchedEffect(
        context,
        taskPresenceKey,
        durablePendingOperations,
        isClearingDownloadTasks,
        isDownloadTaskClearPresentationActive,
        isDownloadTaskClearPresentationCleared
    ) {
        if (
            isClearingDownloadTasks ||
                isDownloadTaskClearPresentationActive ||
                isDownloadTaskClearPresentationCleared
        ) {
            bootstrapProbeResult = DownloadProgressBootstrapProbeResult.Resolved(
                DownloadProgressBootstrapState()
            )
            explicitResumeCandidates = emptyList()
            return@LaunchedEffect
        }
        val nextBootstrapProbeResult = loadDownloadProgressBootstrapState(
            context, taskPresenceKey,
            retryEmptyResult = bootstrapProbeResult == null
        )
        bootstrapProbeResult = nextBootstrapProbeResult
        val nextBootstrapState = (nextBootstrapProbeResult as?
            DownloadProgressBootstrapProbeResult.Resolved)?.state
        explicitResumeCandidates = visibleExplicitResumeCandidates(
            candidates = nextBootstrapState?.explicitResumeCandidates.orEmpty(),
            activeSongKeys = taskPresenceKey
        )
    }
    val bootstrapState = (bootstrapProbeResult as?
        DownloadProgressBootstrapProbeResult.Resolved)?.state
    val initialProbeState = when (bootstrapProbeResult) {
        null -> DownloadProgressInitialProbeState.LOADING
        is DownloadProgressBootstrapProbeResult.Resolved ->
            DownloadProgressInitialProbeState.RESOLVED

        DownloadProgressBootstrapProbeResult.Unavailable ->
            DownloadProgressInitialProbeState.UNAVAILABLE
    }
    val clearFenceActive = isClearingDownloadTasks ||
        isDownloadTaskClearPresentationActive ||
        bootstrapState?.clearFenceActive == true
    LaunchedEffect(clearFenceActive) {
        if (!clearFenceActive) {
            clearTriggeredFromScreen = false
            clearTaskCountHint = 0
            clearTaskCountHighWater = 0
        }
    }
    val explicitResumeSongKeys = remember(explicitResumeCandidates) {
        explicitResumeCandidates.mapTo(linkedSetOf()) { candidate ->
            candidate.song.stableKey()
        }
    }
    val hasUnhydratedDurableTasks = hasUnhydratedDurableDownloadTasks(
        activeSongKeys = taskPresenceKey,
        durablePendingSongKeys = bootstrapState?.durablePendingSongKeys.orEmpty(),
        explicitResumeSongKeys = explicitResumeSongKeys
    )
    val pendingTaskCount = remember(
        taskPresenceKey,
        bootstrapProbeResult,
        explicitResumeSongKeys
    ) {
        (taskPresenceKey +
            (bootstrapState?.durablePendingSongKeys.orEmpty() - explicitResumeSongKeys))
            .size
    }
    val visibleTasks = visibleDownloadProgressTasks(downloadTasks)
    val failedTasks = remember(downloadTasks) { visibleFailedDownloadTasks(downloadTasks) }
    val failedTaskCount = failedTasks.size
    val visibleBatchProgress = batchDownloadProgressForDisplay(batchDownloadProgress)
    val displayedPendingTaskCount = pendingTaskCount + explicitResumeCandidates.size
    val observedClearTaskCount = maxOf(
        downloadTasks.size,
        taskPresenceKey.size,
        displayedPendingTaskCount,
        visibleBatchProgress?.totalSongs ?: 0
    )
    LaunchedEffect(observedClearTaskCount, clearFenceActive) {
        if (!clearFenceActive) {
            clearTaskCountHighWater = maxOf(
                clearTaskCountHighWater,
                observedClearTaskCount
            )
        }
    }
    // 进程在清空期间被杀时，内存进度会丢失，但持久化栅栏仍然有效
    // 先用任务高水位建立可见进度，避免页面退回 0% (0项)
    val clearProgressFallbackCount = maxOf(
        clearTaskCountHint,
        clearTaskCountHighWater,
        downloadTasks.size,
        taskPresenceKey.size,
        bootstrapState?.durablePendingSongKeys?.size ?: 0
    )
    val effectiveClearProgress = resolveDownloadClearProgressOrFallback(
        progress = downloadClearProgress ?: bootstrapState?.clearProgress,
        clearFenceActive = clearFenceActive,
        fallbackItemCount = clearProgressFallbackCount
    )
    val logicalClearComplete = isLogicalDownloadTaskClearComplete(effectiveClearProgress)
    val effectiveIsClearing = isEffectiveDownloadClearInProgress(
        clearFenceActive = clearFenceActive,
        progress = effectiveClearProgress
    )
    val effectivePresentationCleared = isDownloadTaskClearPresentationActive ||
        isDownloadTaskClearPresentationCleared ||
        logicalClearComplete
    val shouldRecheckBootstrap = shouldRecheckDownloadProgressBootstrap(
        initialProbeState = initialProbeState,
        clearFenceActive = clearFenceActive,
        hasUnhydratedDurableTasks = hasUnhydratedDurableTasks,
        isClearing = effectiveIsClearing,
        isClearPresentationCleared = effectivePresentationCleared
    )
    LaunchedEffect(
        context,
        taskPresenceKey,
        durablePendingOperations,
        shouldRecheckBootstrap,
        effectivePresentationCleared,
        isDownloadTaskClearPresentationActive
    ) {
        if (!shouldRecheckBootstrap) return@LaunchedEffect
        var delayMs = DOWNLOAD_PROGRESS_BOOTSTRAP_RECHECK_INITIAL_DELAY_MS
        while (true) {
            delay(delayMs.milliseconds)
            val nextBootstrapProbeResult = loadDownloadProgressBootstrapState(
                context, taskPresenceKey,
                retryEmptyResult = false
            )
            bootstrapProbeResult = nextBootstrapProbeResult
            val nextBootstrapState = (nextBootstrapProbeResult as?
                DownloadProgressBootstrapProbeResult.Resolved)?.state
            val nextExplicitResumeCandidates = visibleExplicitResumeCandidates(
                candidates = nextBootstrapState?.explicitResumeCandidates.orEmpty(),
                activeSongKeys = taskPresenceKey
            )
            explicitResumeCandidates = nextExplicitResumeCandidates
            val nextExplicitResumeSongKeys = nextExplicitResumeCandidates
                .mapTo(linkedSetOf()) { candidate -> candidate.song.stableKey() }
            if (!shouldRecheckDownloadProgressBootstrap(
                    initialProbeState = when (nextBootstrapProbeResult) {
                        is DownloadProgressBootstrapProbeResult.Resolved ->
                            DownloadProgressInitialProbeState.RESOLVED

                        DownloadProgressBootstrapProbeResult.Unavailable ->
                            DownloadProgressInitialProbeState.UNAVAILABLE
                    },
                    clearFenceActive = nextBootstrapState?.clearFenceActive == true,
                    hasUnhydratedDurableTasks = hasUnhydratedDurableDownloadTasks(
                        activeSongKeys = taskPresenceKey,
                        durablePendingSongKeys =
                            nextBootstrapState?.durablePendingSongKeys.orEmpty(),
                        explicitResumeSongKeys = nextExplicitResumeSongKeys
                    ),
                    isClearing = effectiveIsClearing,
                    isClearPresentationCleared = effectivePresentationCleared
                )
            ) return@LaunchedEffect
            delayMs = (delayMs * 2).coerceAtMost(
                DOWNLOAD_PROGRESS_BOOTSTRAP_RECHECK_MAX_DELAY_MS
            )
        }
    }
    val clearTaskCountAtConfirmation = maxOf(
        downloadTasks.size,
        taskPresenceKey.size,
        displayedPendingTaskCount,
        visibleBatchProgress?.totalSongs ?: 0,
        clearTaskCountHighWater
    )
    val presentedClearProgress = resolveDownloadClearPresentationProgress(
        progress = effectiveClearProgress,
        taskCountHint = if (clearTriggeredFromScreen) {
            maxOf(clearTaskCountHint, clearTaskCountHighWater)
        } else {
            clearTaskCountHighWater
        }
    )
    val prioritizeBackgroundCleanup = clearFenceActive &&
        shouldPrioritizeDownloadBackgroundCleanup(
            logicalClearComplete = logicalClearComplete,
            hasVisibleTasks = visibleTasks.isNotEmpty() || failedTasks.isNotEmpty(),
            pendingTaskCount = displayedPendingTaskCount
        )
    val pagePresentation = resolveDownloadProgressPagePresentation(
        initialProbeState = initialProbeState,
        hasVisibleContent = visibleBatchProgress != null ||
            visibleTasks.isNotEmpty() ||
            explicitResumeCandidates.isNotEmpty() ||
            failedTasks.isNotEmpty(),
        hasKnownPendingTasks = pendingTaskCount > 0,
        isClearing = effectiveIsClearing,
        isClearPresentationCleared = effectivePresentationCleared
    )
    val miniPlayerHeight = LocalMiniPlayerHeight.current
    var showClearDialog by remember { mutableStateOf(false) }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text(stringResource(CoreCommonR.string.download_clear_confirm_title)) },
            text = { DialogMessage(stringResource(CoreCommonR.string.download_clear_confirm_message)) },
            confirmButton = {
                DialogActionTextButton(
                    onClick = {
                        context.performHapticFeedback()
                        clearTriggeredFromScreen = true
                        clearTaskCountHint = clearTaskCountAtConfirmation
                        bootstrapProbeResult = DownloadProgressBootstrapProbeResult.Resolved(
                            DownloadProgressBootstrapState()
                        )
                        explicitResumeCandidates = emptyList()
                        GlobalDownloadManager.clearAllDownloadTasks()
                        showClearDialog = false
                    }
                ) {
                    Text(stringResource(CoreCommonR.string.download_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text(stringResource(CoreCommonR.string.download_cancel_action))
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
    ) {
        // 顶部栏
        TopAppBar(
            title = {
                Column {
                    Text(
                        stringResource(CoreCommonR.string.download_progress),
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = when {
                            pagePresentation == DownloadProgressPagePresentation.LOADING ->
                                stringResource(CoreCommonR.string.download_loading_tasks)

                            pagePresentation == DownloadProgressPagePresentation.UNAVAILABLE ->
                                stringResource(CoreCommonR.string.download_loading_tasks_recovering)

                            prioritizeBackgroundCleanup ->
                                stringResource(CoreCommonR.string.download_clear_background_cleanup)

                            effectiveIsClearing -> effectiveClearProgress?.let { progress ->
                                val itemCount = presentedClearProgress?.affectedItemCount
                                    ?: progress.affectedItemCount
                                pluralStringResource(
                                    CoreCommonR.plurals.download_clearing_tasks_with_progress,
                                    itemCount,
                                    progress.displayPercentage,
                                    itemCount
                                )
                            } ?: stringResource(CoreCommonR.string.download_clearing_tasks)

                            visibleBatchProgress != null -> stringResource(
                                CoreCommonR.string.download_progress_with_percentage,
                                visibleBatchProgress.completedSongs,
                                visibleBatchProgress.totalSongs,
                                visibleBatchProgress.percentage
                            )

                            displayedPendingTaskCount > 0 -> pluralStringResource(
                                AppR.plurals.download_tasks_count,
                                displayedPendingTaskCount,
                                displayedPendingTaskCount
                            )

                            failedTaskCount > 0 -> pluralStringResource(
                                AppR.plurals.download_failed_songs_count,
                                failedTaskCount,
                                failedTaskCount
                            )

                            else -> stringResource(CoreCommonR.string.download_no_tasks)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(CoreCommonR.string.action_back))
                }
            },
            modifier = Modifier.scrollToTopOnTitleBarTap { listState.scrollToTopForReselect() },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = Color.Transparent,
                scrolledContainerColor = Color.Transparent
            ),
            actions = {
                IconButton(
                    enabled = !clearFenceActive,
                    onClick = {
                        context.performHapticFeedback()
                        showClearDialog = true
                    }
                ) {
                    Icon(Icons.Default.ClearAll, contentDescription = stringResource(CoreCommonR.string.download_clear_completed))
                }
            }
        )

        when (pagePresentation) {
            DownloadProgressPagePresentation.LOADING -> {
                DownloadProgressInitialLoadingContent()
            }

            DownloadProgressPagePresentation.UNAVAILABLE -> {
                DownloadProgressBootstrapUnavailableContent()
            }

            DownloadProgressPagePresentation.EMPTY,
                DownloadProgressPagePresentation.CLEARING -> {
                DownloadProgressEmptyContent(
                    isClearing = pagePresentation == DownloadProgressPagePresentation.CLEARING,
                    clearProgress = presentedClearProgress,
                    showBackgroundCleanup = prioritizeBackgroundCleanup
                )
            }

            DownloadProgressPagePresentation.CONTENT -> {
                LazyColumn(
                    modifier = Modifier
                        .downloadPageContentWidth()
                        .fillMaxHeight(),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 16.dp,
                        bottom = 16.dp + miniPlayerHeight
                    )
                ) {
                    if (shouldShowDownloadClearProgressCard(
                            clearFenceActive = clearFenceActive,
                            progress = presentedClearProgress
                        )
                    ) {
                        item(key = "download-clear-background-progress") {
                            DownloadClearProgressCard(
                                progress = requireNotNull(presentedClearProgress),
                                backgroundCleanup = prioritizeBackgroundCleanup
                            )
                        }
                    }
                    visibleBatchProgress?.let { progress ->
                        item(key = "batch-overall-progress") {
                            BatchDownloadOverallProgressCard(progress = progress)
                        }
                    }
                    if (shouldShowPendingDownloadSummary(
                            pendingTaskCount = pendingTaskCount,
                            visibleTaskCount = visibleTasks.size
                        )
                    ) {
                        item(key = "pending-download-summary") {
                            PendingDownloadSummaryCard(count = pendingTaskCount)
                        }
                    }
                    if (explicitResumeCandidates.isNotEmpty()) {
                        item(key = "explicit-resume-summary") {
                            ExplicitResumeSummaryCard(
                                count = explicitResumeCandidates.size
                            )
                        }
                        items(
                            items = explicitResumeCandidates,
                            key = { candidate -> candidate.operationId },
                            contentType = { "explicit-resume" }
                        ) { candidate ->
                            ExplicitResumeTaskItem(
                                candidate = candidate,
                                onResume = {
                                    if (!effectiveIsClearing) {
                                        context.performHapticFeedback()
                                        coroutineScope.launch {
                                            val schedule = runCatching {
                                                resumeExplicitDownload(context, candidate)
                                            }.logFailure("DownloadProgress") { "Resume download failed: operation=${candidate.operationId}" }.getOrNull()
                                            if (schedule is DownloadExecutionSchedule.Scheduled ||
                                                schedule is DownloadExecutionSchedule.Deferred
                                            ) {
                                                explicitResumeCandidates = explicitResumeCandidates
                                                    .filterNot { item ->
                                                        item.operationId == candidate.operationId
                                                    }
                                            }
                                        }
                                    }
                                }
                            )
                        }
                    }
                    items(
                        items = visibleTasks,
                        key = { it.song.stableKey() },
                        contentType = { "download-task" }
                    ) { task ->
                        val songKey = task.song.stableKey()
                        DownloadTaskItem(
                            task = task,
                            onCancel = {
                                context.performHapticFeedback()
                                GlobalDownloadManager.cancelDownloadTask(songKey)
                            },
                            onResume = {
                                if (!effectiveIsClearing) {
                                    context.performHapticFeedback()
                                    GlobalDownloadManager.resumeDownloadTask(context, songKey)
                                }
                            },
                            actionsEnabled = !effectiveIsClearing,
                            modifier = Modifier.animateItem(
                                fadeInSpec = tween(durationMillis = 250),
                                fadeOutSpec = tween(durationMillis = 250),
                                placementSpec = tween(durationMillis = 250)
                            )
                        )
                    }
                    if (failedTasks.isNotEmpty()) {
                        item(key = "failed-download-summary") {
                            FailedDownloadSummaryCard(
                                count = failedTaskCount,
                                enabled = !effectiveIsClearing,
                                onClearFailed = {
                                    context.performHapticFeedback()
                                    GlobalDownloadManager.clearFailedDownloadTasks()
                                }
                            )
                        }
                        items(
                            items = failedTasks,
                            key = { task -> "failed:${task.song.stableKey()}" },
                            contentType = { "failed-download" }
                        ) { task ->
                            val songKey = task.song.stableKey()
                            DownloadTaskItem(
                                task = task,
                                onCancel = {},
                                onResume = {
                                    if (!effectiveIsClearing) {
                                        context.performHapticFeedback()
                                        GlobalDownloadManager.resumeDownloadTask(context, songKey)
                                    }
                                },
                                actionsEnabled = !effectiveIsClearing,
                                modifier = Modifier.animateItem(
                                    fadeInSpec = tween(durationMillis = 250),
                                    fadeOutSpec = tween(durationMillis = 250),
                                    placementSpec = tween(durationMillis = 250)
                                )
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadProgressInitialLoadingContent() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator()
    }
}

@Composable
private fun DownloadProgressBootstrapUnavailableContent() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp)
        ) {
            CircularProgressIndicator()
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = stringResource(CoreCommonR.string.download_loading_tasks_recovering),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
