package moe.ouom.neriplayer.ui.screen.playlist.sourcesync

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncConfig
import moe.ouom.neriplayer.ui.component.control.CircularProgressIndicator
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

@Composable
internal fun PlaylistSourceSyncDetailAction(
    playlistId: Long,
    isSystemPlaylist: Boolean,
    onOpenSheet: () -> Unit
) {
    if (isSystemPlaylist || !AppContainer.isInitialized()) return
    val manager = remember { AppContainer.playlistSourceSyncManager }
    val runtimeStates by manager.runtimeStates.collectAsStateWithLifecycle()
    val syncing = runtimeStates[playlistId]?.syncing == true
    HapticIconButton(onClick = onOpenSheet) {
        if (syncing) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            Icon(
                imageVector = Icons.Outlined.Sync,
                contentDescription = stringResource(AppR.string.playlist_source_sync_title)
            )
        }
    }
}

@Composable
internal fun PlaylistSourceSyncDetailBannerHost(
    playlistId: Long,
    isSystemPlaylist: Boolean,
    backgroundColor: Color,
    offlineMode: Boolean,
    snackbarHostState: SnackbarHostState,
    onOpenSheet: () -> Unit
) {
    if (isSystemPlaylist || !AppContainer.isInitialized()) return
    val resources = LocalResources.current
    val scope = rememberStorageSafeScope()
    val manager = remember { AppContainer.playlistSourceSyncManager }
    val config: PlaylistSyncConfig? by remember(manager, playlistId) {
        manager.observeConfig(playlistId)
    }.collectAsStateWithLifecycle(initialValue = null)
    val runtimeStates by manager.runtimeStates.collectAsStateWithLifecycle()
    val syncing = runtimeStates[playlistId]?.syncing == true
    if (!syncing && config?.hasAnyFailure != true) return
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(backgroundColor)
    ) {
        PlaylistSourceSyncBanner(
            config = config,
            syncing = syncing,
            offlineMode = offlineMode,
            onRetrySync = {
                scope.launch {
                    val result = manager.syncPlaylist(
                        playlistId = playlistId,
                        forceRefresh = true,
                        respectCooldown = false
                    )
                    snackbarHostState.showNeriSnackbar(formatPlaylistSourceSyncResult(resources, result))
                }
            },
            onManageSources = onOpenSheet
        )
    }
}

@Composable
internal fun PlaylistSourceSyncDetailSheetHost(
    visible: Boolean,
    playlistId: Long,
    playlistName: String,
    offlineMode: Boolean,
    snackbarHostState: SnackbarHostState,
    onDismiss: () -> Unit
) {
    if (!visible || !AppContainer.isInitialized()) return
    val scope = rememberStorageSafeScope()
    PlaylistSourceSyncSheet(
        playlistId = playlistId,
        playlistName = playlistName,
        offlineMode = offlineMode,
        onDismissRequest = onDismiss,
        onSyncMessage = { message ->
            scope.launch { snackbarHostState.showNeriSnackbar(message) }
        }
    )
}
