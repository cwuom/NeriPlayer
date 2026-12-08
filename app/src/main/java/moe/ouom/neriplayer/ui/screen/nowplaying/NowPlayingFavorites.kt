package moe.ouom.neriplayer.ui.screen.nowplaying

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.settings.playback.FavoriteTarget
import moe.ouom.neriplayer.ui.screen.playlist.rememberFavoriteSongLookup

internal data class NowPlayingFavoriteState(
    val liked: Boolean,
    val enabled: Boolean,
    val onRemoteClick: (() -> Unit)?,
    val showLocalSelection: (Boolean) -> Unit
)

@Composable
internal fun rememberNowPlayingFavorite(
    song: SongItem?,
    playlists: List<LocalPlaylist>,
    localPlaylistsReady: Boolean,
    remoteActionsEnabled: Boolean,
    onRemoteFailure: suspend () -> Unit
): NowPlayingFavoriteState {
    val lookup = rememberFavoriteSongLookup(playlists, LocalContext.current)
    val locallyLiked = remember(song, lookup) { song?.let(lookup::contains) == true }
    var localOverride by remember(song) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(playlists, song?.id) { localOverride = null }
    LaunchedEffect(locallyLiked) {
        if (localOverride == locallyLiked) localOverride = null
    }
    val remote = rememberNowPlayingNeteaseFavorite(song, remoteActionsEnabled, locallyLiked, onRemoteFailure)
    return NowPlayingFavoriteState(
        liked = remote?.liked ?: localOverride ?: locallyLiked,
        enabled = remote?.enabled ?: localPlaylistsReady,
        onRemoteClick = remote?.onClick,
        showLocalSelection = { localOverride = it }
    )
}

private data class NowPlayingNeteaseFavorite(
    val liked: Boolean,
    val enabled: Boolean,
    val onClick: () -> Unit
)

@Composable
private fun rememberNowPlayingNeteaseFavorite(
    song: SongItem?,
    available: Boolean,
    locallyLiked: Boolean,
    onFailure: suspend () -> Unit
): NowPlayingNeteaseFavorite? {
    val sync = remember { AppContainer.neteaseFavoriteSync }
    val target by AppContainer.settingsRepo.favoriteTargetFlow.collectAsStateWithLifecycle(FavoriteTarget.LOCAL)
    val favorites by sync.favorites.collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()
    var updating by remember { mutableStateOf(false) }
    val id = remember(song) { song?.let(FavoritesPlaylist::originalNeteaseSongId) }
    if (!available || song == null || id == null || target == FavoriteTarget.LOCAL) return null

    val visibleFavorites = favorites
    val liked = visibleFavorites?.ids?.contains(id) ?: (target == FavoriteTarget.BOTH && locallyLiked)
    return NowPlayingNeteaseFavorite(
        liked = liked,
        enabled = !updating,
        onClick = {
            if (!updating) {
                updating = true
                scope.launch {
                    val saved = try {
                        if (visibleFavorites == null) sync.refresh()
                        else sync.setLiked(song, !liked, visibleFavorites.account)
                    } finally {
                        updating = false
                    }
                    if (!saved) onFailure()
                }
            }
        }
    )
}
