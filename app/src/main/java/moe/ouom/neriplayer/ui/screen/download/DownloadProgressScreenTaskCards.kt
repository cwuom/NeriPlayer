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

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import moe.ouom.neriplayer.core.download.resource.AutomaticDownloadSpace
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.ui.theme.neriRoundedShape
import moe.ouom.neriplayer.data.model.download.DownloadProgress
import moe.ouom.neriplayer.data.model.download.DownloadStage
import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import moe.ouom.neriplayer.ui.component.control.LinearProgressIndicator
import moe.ouom.neriplayer.ui.component.control.TextButton
import moe.ouom.neriplayer.ui.component.control.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.download.BatchDownloadOverallProgress
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.download.DownloadTask
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.core.download.admission.DownloadClearVisibility
import moe.ouom.neriplayer.core.download.presentation.ExplicitDownloadResumeCandidate
import moe.ouom.neriplayer.core.download.presentation.downloadFailureReasonMessageRes
import moe.ouom.neriplayer.core.download.presentation.formatDownloadTransferProgress
import moe.ouom.neriplayer.core.download.presentation.isDownloadTaskCancellable
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull
import moe.ouom.neriplayer.ui.component.download.downloadStageLabelResource
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassRole
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSurface
import moe.ouom.neriplayer.R as AppR

@Composable
internal fun DownloadProgressEmptyContent(
    isClearing: Boolean,
    clearProgress: DownloadClearVisibility.ClearProgress?,
    showBackgroundCleanup: Boolean
) {
    val visibleClearProgress = clearProgress?.takeIf { isClearing || showBackgroundCleanup }
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp)
        ) {
            Icon(
                Icons.Outlined.CloudDownload,
                contentDescription = null,
                modifier = Modifier.size(64.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(16.dp))
            if (visibleClearProgress != null) {
                DownloadClearProgressSummary(
                    progress = visibleClearProgress,
                    backgroundCleanup = showBackgroundCleanup
                )
            } else {
                Text(
                    text = stringResource(
                        if (isClearing) {
                            CoreCommonR.string.download_clearing_tasks
                        } else {
                            CoreCommonR.string.download_no_tasks
                        }
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
internal fun DownloadClearProgressCard(
    progress: DownloadClearVisibility.ClearProgress,
    backgroundCleanup: Boolean
) {
    val shape = neriRoundedShape(12.dp)
    val baseColor = MaterialTheme.colorScheme.surfaceVariant
    AdvancedGlassSurface(
        role = AdvancedGlassRole.SemanticCard,
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        fallbackColor = baseColor.copy(alpha = 0.3f),
        tintColor = baseColor
    ) {
        DownloadClearProgressSummary(
            progress = progress,
            backgroundCleanup = backgroundCleanup,
            modifier = Modifier.padding(16.dp)
        )
    }
}

@Composable
private fun DownloadClearProgressSummary(
    progress: DownloadClearVisibility.ClearProgress,
    backgroundCleanup: Boolean,
    modifier: Modifier = Modifier
) {
    val animatedProgressFraction by animateFloatAsState(
        targetValue = progress.displayFraction,
        animationSpec = tween(durationMillis = 220),
        label = "download clear progress"
    )
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = if (backgroundCleanup) {
                stringResource(CoreCommonR.string.download_clear_background_cleanup)
            } else {
                stringResource(CoreCommonR.string.download_clearing_tasks)
            },
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = pluralStringResource(
                CoreCommonR.plurals.download_clearing_tasks_with_progress,
                progress.affectedItemCount,
                progress.displayPercentage,
                progress.affectedItemCount
            ) + " · " + stringResource(downloadClearPhaseLabelRes(progress.phase)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = stringResource(
                CoreCommonR.string.download_clear_stage_progress,
                progress.completedSteps.coerceIn(0, progress.totalSteps.coerceAtLeast(0)),
                progress.totalSteps.coerceAtLeast(0)
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        LinearProgressIndicator(
            progress = { animatedProgressFraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(neriRoundedShape(2.dp))
        )
        Text(
            text = if (progress.totalItemCount > 0) {
                pluralStringResource(
                    CoreCommonR.plurals.download_clear_item_progress,
                    progress.totalItemCount,
                    progress.completedItemCount,
                    progress.totalItemCount
                )
            } else {
                stringResource(downloadClearUncountedItemProgressRes(progress))
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

internal fun downloadClearPhaseLabelRes(phase: DownloadClearVisibility.ClearPhase): Int = when (phase) {
    DownloadClearVisibility.ClearPhase.PREPARING ->
        CoreCommonR.string.download_clear_phase_preparing

    DownloadClearVisibility.ClearPhase.CANCELLING ->
        CoreCommonR.string.download_clear_phase_cancelling

    DownloadClearVisibility.ClearPhase.CLEANING ->
        CoreCommonR.string.download_clear_phase_cleaning

    DownloadClearVisibility.ClearPhase.PURGING ->
        CoreCommonR.string.download_clear_phase_purging
}

internal fun downloadClearUncountedItemProgressRes(progress: DownloadClearVisibility.ClearProgress): Int = when {
    progress.phase == DownloadClearVisibility.ClearPhase.PURGING &&
        progress.completedSteps >= progress.totalSteps ->
        CoreCommonR.string.download_clear_item_progress_empty

    progress.phase == DownloadClearVisibility.ClearPhase.CLEANING ->
        CoreCommonR.string.download_clear_item_progress_scanning

    else -> CoreCommonR.string.download_clear_item_progress_pending
}

@Composable
internal fun DownloadTaskItem(
    task: DownloadTask,
    onCancel: () -> Unit,
    onResume: () -> Unit,
    actionsEnabled: Boolean,
    modifier: Modifier = Modifier
) {
    val songName = remember(task.song) { task.song.displayName() }
    val songArtist = remember(task.song) { task.song.displayArtist() }
    val shape = neriRoundedShape(12.dp)
    val baseColor = MaterialTheme.colorScheme.surfaceVariant
    AdvancedGlassSurface(
        role = AdvancedGlassRole.SemanticCard,
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        fallbackColor = baseColor.copy(alpha = 0.3f),
        tintColor = baseColor
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                DownloadTaskStatusIcon(task.status)

                Spacer(modifier = Modifier.width(12.dp))

                Column(
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = songName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = songArtist,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                DownloadTaskActionButton(
                    task = task,
                    onCancel = onCancel,
                    onResume = onResume,
                    actionsEnabled = actionsEnabled
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            DownloadTaskProgressSection(task = task)
        }
    }
}

@Composable
internal fun BatchDownloadOverallProgressCard(progress: BatchDownloadOverallProgress) {
    val shape = neriRoundedShape(12.dp)
    val baseColor = MaterialTheme.colorScheme.surfaceVariant
    AdvancedGlassSurface(
        role = AdvancedGlassRole.SemanticCard,
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        fallbackColor = baseColor.copy(alpha = 0.3f),
        tintColor = baseColor
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(
                    CoreCommonR.string.download_progress_with_percentage,
                    progress.completedSongs,
                    progress.totalSongs,
                    progress.percentage
                ),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            LinearProgressIndicator(
                progress = { progress.fraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(neriRoundedShape(2.dp))
            )
        }
    }
}

@Composable
internal fun PendingDownloadSummaryCard(count: Int) {
    val shape = neriRoundedShape(12.dp)
    val baseColor = MaterialTheme.colorScheme.surfaceVariant
    AdvancedGlassSurface(
        role = AdvancedGlassRole.SemanticCard,
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        fallbackColor = baseColor.copy(alpha = 0.3f),
        tintColor = baseColor
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = pluralStringResource(AppR.plurals.download_tasks_count, count, count),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium
            )
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(neriRoundedShape(2.dp))
            )
        }
    }
}

@Composable
internal fun FailedDownloadSummaryCard(
    count: Int,
    enabled: Boolean,
    onClearFailed: () -> Unit
) {
    val shape = neriRoundedShape(12.dp)
    val baseColor = MaterialTheme.colorScheme.errorContainer
    AdvancedGlassSurface(
        role = AdvancedGlassRole.SemanticCard,
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        fallbackColor = baseColor.copy(alpha = 0.35f),
        tintColor = baseColor
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = pluralStringResource(
                        AppR.plurals.download_failed_songs_count,
                        count,
                        count
                    ),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
                TextButton(onClick = onClearFailed, enabled = enabled) {
                    Text(stringResource(CoreCommonR.string.download_clear_failed_tasks))
                }
            }
            Text(
                text = stringResource(CoreCommonR.string.download_failed_tasks_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
        }
    }
}

@Composable
internal fun ExplicitResumeSummaryCard(count: Int) {
    val shape = neriRoundedShape(12.dp)
    val baseColor = MaterialTheme.colorScheme.surfaceVariant
    AdvancedGlassSurface(
        role = AdvancedGlassRole.SemanticCard,
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        fallbackColor = baseColor.copy(alpha = 0.3f),
        tintColor = baseColor
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = pluralStringResource(
                    AppR.plurals.download_explicit_resume_count,
                    count,
                    count
                ),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = stringResource(CoreCommonR.string.download_explicit_resume_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun ExplicitResumeTaskItem(
    candidate: ExplicitDownloadResumeCandidate,
    onResume: () -> Unit
) {
    val shape = neriRoundedShape(12.dp)
    val baseColor = MaterialTheme.colorScheme.surfaceVariant
    AdvancedGlassSurface(
        role = AdvancedGlassRole.SemanticCard,
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        fallbackColor = baseColor.copy(alpha = 0.3f),
        tintColor = baseColor
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Outlined.PauseCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = candidate.song.displayName(),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(CoreCommonR.string.download_explicit_resume_status),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = candidate.song.displayArtist(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            IconButton(onClick = onResume) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = stringResource(CoreCommonR.string.download_resume),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

internal fun downloadTaskStatusIcon(status: DownloadStatus): ImageVector = when (status) {
    DownloadStatus.QUEUED -> Icons.Default.Schedule
    DownloadStatus.DOWNLOADING -> Icons.Default.CloudDownload
    DownloadStatus.WAITING_NETWORK -> Icons.Default.Schedule
    DownloadStatus.COMPLETED -> Icons.Default.CheckCircle
    DownloadStatus.FAILED -> Icons.Default.Error
    DownloadStatus.CANCELLED -> Icons.Default.Cancel
}

internal fun downloadTaskStatusTint(status: DownloadStatus, colorScheme: ColorScheme): Color =
    when (status) {
        DownloadStatus.QUEUED -> colorScheme.onSurfaceVariant
        DownloadStatus.DOWNLOADING -> colorScheme.primary
        DownloadStatus.WAITING_NETWORK -> colorScheme.onSurfaceVariant
        DownloadStatus.COMPLETED -> colorScheme.tertiary
        DownloadStatus.FAILED -> colorScheme.error
        DownloadStatus.CANCELLED -> colorScheme.onSurfaceVariant
    }

@Composable
private fun DownloadTaskStatusIcon(status: DownloadStatus) {
    Icon(
        imageVector = downloadTaskStatusIcon(status),
        contentDescription = null,
        tint = downloadTaskStatusTint(status, MaterialTheme.colorScheme),
        modifier = Modifier.size(24.dp)
    )
}

internal fun isDownloadTaskWaitingToRetry(task: DownloadTask): Boolean =
    task.status == DownloadStatus.WAITING_NETWORK ||
        task.progress?.stage == DownloadStage.WAITING_RETRY

@Composable
private fun DownloadTaskActionButton(
    task: DownloadTask,
    onCancel: () -> Unit,
    onResume: () -> Unit,
    actionsEnabled: Boolean
) {
    when (task.status) {
        DownloadStatus.QUEUED,
        DownloadStatus.WAITING_NETWORK,
        DownloadStatus.DOWNLOADING -> {
            if (isDownloadTaskWaitingToRetry(task)) {
                IconButton(onClick = onResume, enabled = actionsEnabled) {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = stringResource(CoreCommonR.string.download_resume),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
            val cancellable = isDownloadTaskCancellable(task)
            val actionEnabled = cancellable && actionsEnabled
            IconButton(onClick = onCancel, enabled = actionEnabled) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = stringResource(
                        if (actionEnabled) CoreCommonR.string.download_cancel_download else CoreCommonR.string.download_finalizing
                    ),
                    tint = if (actionEnabled) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }

        DownloadStatus.CANCELLED,
        DownloadStatus.FAILED -> {
            IconButton(onClick = onResume, enabled = actionsEnabled) {
                Icon(
                    Icons.Default.Refresh,
                    contentDescription = stringResource(CoreCommonR.string.download_to_local),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }

        else -> Unit
    }
}

@Composable
private fun DownloadTaskProgressSection(task: DownloadTask) {
    val context = LocalContext.current
    // 查询网络要跨进程，列表里只有等待网络的任务需要它
    val onMobileData = remember(context, task.status) {
        task.status == DownloadStatus.WAITING_NETWORK && context.isOnMobileData()
    }
    val statusLabel = downloadTaskStatusLabelRes(task, onMobileData)
    if (statusLabel == null) {
        DownloadTaskActiveProgress(task.progress)
        return
    }
    Text(
        text = task.failureMessage ?: heldAutomaticDownloadLabel(task) ?: stringResource(statusLabel),
        style = MaterialTheme.typography.bodySmall,
        color = downloadTaskStatusTint(task.status, MaterialTheme.colorScheme)
    )
    if (task.status == DownloadStatus.WAITING_NETWORK) {
        task.progress?.let { progress ->
            DownloadTaskRetainedProgress(progress)
        }
    }
}

/** 自动下载因为空间不足停着时说明原因，否则看起来像一直排不到 */
@Composable
private fun heldAutomaticDownloadLabel(task: DownloadTask): String? {
    val held by AutomaticDownloadSpace.heldSongKeys.collectAsState()
    return heldAutomaticDownloadLabel(task, held)
}

@Composable
internal fun heldAutomaticDownloadLabel(task: DownloadTask, held: Set<String>): String? {
    if (task.status != DownloadStatus.QUEUED || task.song.stableKey() !in held) return null
    return stringResource(CoreCommonR.string.download_automatic_paused_space, AutomaticDownloadSpace.MINIMUM_FREE_GB)
}

private fun Context.isOnMobileData(): Boolean {
    val networkType = currentDownloadNetworkTypeOrNull()
    return networkType != null && networkType != TrafficNetworkType.WIFI
}

/** null while downloading, where the label follows the live progress stage instead */
internal fun downloadTaskStatusLabelRes(task: DownloadTask, onMobileData: Boolean = false): Int? = when (task.status) {
    DownloadStatus.QUEUED -> queuedDownloadTaskLabelRes(task.progress)
    DownloadStatus.WAITING_NETWORK -> waitingNetworkDownloadTaskLabelRes(task.progress, onMobileData)
    DownloadStatus.DOWNLOADING -> null
    DownloadStatus.COMPLETED -> CoreCommonR.string.download_completed
    DownloadStatus.FAILED -> downloadFailureReasonMessageRes(task) ?: CoreCommonR.string.download_failed
    DownloadStatus.CANCELLED -> CoreCommonR.string.download_cancelled_status
}

private fun queuedDownloadTaskLabelRes(progress: DownloadProgress?): Int =
    progress?.stage?.let(::downloadStageLabelResource)
        ?: CoreCommonR.string.download_queued_status

private fun waitingNetworkDownloadTaskLabelRes(progress: DownloadProgress?, onMobileData: Boolean): Int =
    progress?.stage
        ?.takeIf { it == DownloadStage.WAITING_DELETE_CLEANUP }
        ?.let(::downloadStageLabelResource)
        ?: if (onMobileData) CoreCommonR.string.download_waiting_wifi else CoreCommonR.string.download_waiting_network_recovery

@Composable
private fun DownloadTaskActiveProgress(progress: DownloadProgress?) {
    if (progress == null) {
        DownloadTaskStatusLine(CoreCommonR.string.download_waiting_host)
        Spacer(modifier = Modifier.height(4.dp))
        DownloadTaskIndeterminateProgress()
        return
    }
    if (progress.stage == DownloadStage.WAITING_RETRY) {
        DownloadTaskStatusLine(CoreCommonR.string.download_waiting_retry)
        DownloadTaskRetainedProgress(progress)
        return
    }
    if (progress.stage == DownloadStage.FINALIZING) {
        DownloadTaskStatusLine(CoreCommonR.string.download_finalizing)
        Spacer(modifier = Modifier.height(4.dp))
        DownloadTaskIndeterminateProgress()
        return
    }
    val stageLabel = downloadStageLabelResource(progress.stage)
    if (stageLabel != null) {
        DownloadTaskStatusLine(stageLabel)
        Spacer(modifier = Modifier.height(4.dp))
        DownloadTaskRetainedProgress(progress)
        return
    }
    Text(
        text = formatDownloadTransferProgress(progress),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.primary
    )
    Spacer(modifier = Modifier.height(4.dp))
    DownloadTaskProgressBar(progress)
}

@Composable
private fun DownloadTaskStatusLine(textRes: Int) {
    Text(
        text = stringResource(textRes),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun DownloadTaskRetainedProgress(progress: DownloadProgress) {
    Spacer(modifier = Modifier.height(4.dp))
    Text(
        text = formatDownloadTransferProgress(progress, showSpeed = false),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.primary
    )
    Spacer(modifier = Modifier.height(4.dp))
    DownloadTaskProgressBar(progress)
}

@Composable
private fun DownloadTaskProgressBar(progress: DownloadProgress) {
    if (progress.totalBytes > 0L) {
        val progressFraction = (progress.bytesRead.toFloat() / progress.totalBytes.toFloat())
            .coerceIn(0f, 1f)
        LinearProgressIndicator(
            progress = { progressFraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(neriRoundedShape(2.dp))
        )
    } else {
        DownloadTaskIndeterminateProgress()
    }
}

@Composable
private fun DownloadTaskIndeterminateProgress() {
    LinearProgressIndicator(
        modifier = Modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(neriRoundedShape(2.dp))
    )
}
