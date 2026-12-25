package moe.ouom.neriplayer.ui.screen.playlist.sourcesync

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceSyncRuntimeState
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncConfig
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem

@Stable
internal class PlaylistSourceSyncLibraryState(
    val configsByPlaylistId: Map<Long, PlaylistSyncConfig>,
    val runtimeByPlaylistId: Map<Long, PlaylistSourceSyncRuntimeState>,
    val onSyncNow: (Long) -> Unit
)

@Composable
internal fun rememberPlaylistSourceSyncLibraryState(): PlaylistSourceSyncLibraryState {
    val initialized = AppContainer.isInitialized()
    val manager = remember(initialized) {
        if (initialized) AppContainer.playlistSourceSyncManager else null
    }
    val scope = rememberCoroutineScope()
    val configs by remember(manager) {
        manager?.observeConfigs() ?: flowOf(emptyList())
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val runtimeStates by remember(manager) {
        manager?.runtimeStates ?: flowOf(emptyMap())
    }.collectAsStateWithLifecycle(initialValue = emptyMap())
    val byId = remember(configs) { configs.associateBy { it.playlistId } }
    return remember(byId, runtimeStates, manager) {
        PlaylistSourceSyncLibraryState(
            configsByPlaylistId = byId,
            runtimeByPlaylistId = runtimeStates,
            onSyncNow = { playlistId ->
                manager?.let { mgr ->
                    scope.launch {
                        mgr.syncPlaylist(playlistId = playlistId, forceRefresh = true, respectCooldown = false)
                    }
                }
            }
        )
    }
}

@Composable
internal fun LocalPlaylistSyncSupportingText(
    songCount: Int,
    config: PlaylistSyncConfig?,
    syncing: Boolean
) {
    val countText = pluralStringResource(AppR.plurals.library_song_count, songCount, songCount)
    val syncSuffix = when {
        syncing -> stringResource(AppR.string.playlist_source_sync_syncing)
        config == null || config.sources.isEmpty() -> null
        config.hasAnyFailure -> stringResource(AppR.string.playlist_source_sync_card_error)
        else -> stringResource(AppR.string.playlist_source_sync_card_badge, config.sources.size)
    }
    val text = if (syncSuffix == null) countText else "$countText · $syncSuffix"
    val color = if (!syncing && config?.hasAnyFailure == true) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(
        text = text,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
internal fun LocalPlaylistSyncMenuItems(
    playlist: LocalPlaylist,
    config: PlaylistSyncConfig?,
    syncing: Boolean,
    offlineMode: Boolean,
    onDismissMenu: () -> Unit,
    onManageSources: () -> Unit,
    onSyncNow: () -> Unit
) {
    if (!AppContainer.isInitialized()) return
    DropdownMenuItem(
        text = { Text(stringResource(AppR.string.playlist_source_sync_title)) },
        onClick = {
            onDismissMenu()
            onManageSources()
        }
    )
    if (config != null && config.enabledSources.isNotEmpty()) {
        DropdownMenuItem(
            text = { Text(stringResource(AppR.string.playlist_source_sync_now)) },
            enabled = !syncing && !offlineMode,
            onClick = {
                onDismissMenu()
                onSyncNow()
            }
        )
    }
}
