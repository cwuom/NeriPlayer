package moe.ouom.neriplayer.ui.screen.playlist.sourcesync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SyncProblem
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncConfig
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.haptic.HapticTextButton

@Composable
internal fun PlaylistSourceSyncBanner(
    config: PlaylistSyncConfig?,
    syncing: Boolean,
    offlineMode: Boolean,
    onRetrySync: () -> Unit,
    onManageSources: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!syncing && config?.hasAnyFailure != true) return
    val isError = !syncing && config?.hasAnyFailure == true
    val containerColor = if (isError) {
        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f)
    } else {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.56f)
    }
    val contentColor = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (syncing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.5.dp
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.SyncProblem,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(22.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                val failedCount = config?.sources.orEmpty().count { it.enabled && it.lastStatus.isError() }
                Text(
                    text = if (syncing) {
                        stringResource(AppR.string.playlist_source_sync_banner_syncing_title)
                    } else {
                        stringResource(AppR.string.playlist_source_sync_banner_error_title, failedCount)
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (syncing) {
                        stringResource(
                            AppR.string.playlist_source_sync_banner_syncing_subtitle,
                            config?.enabledSources?.size ?: 0
                        )
                    } else {
                        stringResource(AppR.string.playlist_source_sync_banner_error_subtitle)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor.copy(alpha = 0.82f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!syncing) {
                if (!offlineMode) {
                    HapticTextButton(onClick = onRetrySync) {
                        Text(stringResource(AppR.string.playlist_source_sync_retry), color = contentColor)
                    }
                }
                HapticTextButton(onClick = onManageSources) {
                    Text(stringResource(AppR.string.playlist_source_sync_manage_short), color = contentColor)
                }
            }
        }
    }
}
