package moe.ouom.neriplayer.ui.screen.playlist.sourcesync

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.flowOf
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceSyncRuntimeState
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncConfig
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem

@Stable
internal class PlaylistSourceSyncLibraryState(
    val configsByPlaylistId: Map<Long, PlaylistSyncConfig>,
    val runtimeByPlaylistId: Map<Long, PlaylistSourceSyncRuntimeState>
)

@Composable
internal fun rememberPlaylistSourceSyncLibraryState(): PlaylistSourceSyncLibraryState {
    val initialized = AppContainer.isInitialized()
    val manager = remember(initialized) {
        if (initialized) AppContainer.playlistSourceSyncManager else null
    }
    val configs by remember(manager) {
        manager?.observeConfigs() ?: flowOf(emptyList())
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val runtimeStates by remember(manager) {
        manager?.runtimeStates ?: flowOf(emptyMap())
    }.collectAsStateWithLifecycle(initialValue = emptyMap())
    val byId = remember(configs) { configs.associateBy { it.playlistId } }
    return remember(byId, runtimeStates) {
        PlaylistSourceSyncLibraryState(
            configsByPlaylistId = byId,
            runtimeByPlaylistId = runtimeStates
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
    // 整个歌单关了自动同步，或者来源全关了，就不再说它会自动同步
    val automaticSources = if (config?.autoSyncEnabled == true) config.enabledSources.size else 0
    val syncSuffix = when {
        syncing -> stringResource(AppR.string.playlist_source_sync_syncing)
        config?.hasAnyFailure == true -> stringResource(AppR.string.playlist_source_sync_card_error)
        automaticSources > 0 -> stringResource(AppR.string.playlist_source_sync_card_badge, automaticSources)
        else -> null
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
    onDismissMenu: () -> Unit,
    onManageSources: () -> Unit
) {
    if (!AppContainer.isInitialized()) return
    DropdownMenuItem(
        text = { Text(stringResource(AppR.string.playlist_source_sync_title)) },
        onClick = {
            onDismissMenu()
            onManageSources()
        }
    )
}
