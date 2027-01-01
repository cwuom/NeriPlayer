package moe.ouom.neriplayer.ui.component.download

import moe.ouom.neriplayer.data.identity.stableKey

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.download.DownloadTask
import moe.ouom.neriplayer.core.download.presentation.downloadFailureReasonMessageRes
import moe.ouom.neriplayer.core.download.presentation.visibleFailedDownloadTasks
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.ui.component.song.songTitleText
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.R as AppR

@Composable
internal fun FailedDownloadTaskList(
    tasks: List<DownloadTask>,
    onRetry: (String) -> Unit,
    onClearFailed: () -> Unit,
    modifier: Modifier = Modifier,
    maxHeight: Dp = 240.dp
) {
    val failedTasks = remember(tasks) { visibleFailedDownloadTasks(tasks) }
    if (failedTasks.isEmpty()) return

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = pluralStringResource(
                    AppR.plurals.download_failed_songs_count,
                    failedTasks.size,
                    failedTasks.size
                ),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.error
            )
            HapticTextButton(onClick = onClearFailed) {
                Text(stringResource(CoreCommonR.string.download_clear_failed_tasks))
            }
        }
        Text(
            text = stringResource(CoreCommonR.string.download_failed_tasks_summary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // 批量下载几千首时可能有上千条失败，只组合看得见的几行
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(items = failedTasks, key = { task -> "${task.song.stableKey()}#${task.attemptId}" }) { task ->
                FailedDownloadTaskRow(task = task, onRetry = onRetry)
            }
        }
    }
}

@Composable
private fun FailedDownloadTaskRow(task: DownloadTask, onRetry: (String) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Default.Error,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.error
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = songTitleText(task.song),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = task.song.displayArtist(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            (task.failureMessage ?: downloadFailureReasonMessageRes(task)?.let { stringResource(it) })?.let { reason ->
                Text(
                    text = reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
        HapticIconButton(
            onClick = { onRetry(task.song.stableKey()) }
        ) {
            Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = stringResource(CoreCommonR.string.download_resume),
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}
