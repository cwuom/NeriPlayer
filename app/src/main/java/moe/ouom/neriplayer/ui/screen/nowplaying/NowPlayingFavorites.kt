package moe.ouom.neriplayer.ui.screen.nowplaying

import android.content.Context
import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.playlist.favorites.NeteaseFavoriteWriteResult
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.settings.playback.FavoriteTarget
import moe.ouom.neriplayer.ui.screen.playback.nextFavoriteStateAfterTap
import moe.ouom.neriplayer.ui.screen.playback.shouldConfirmFavoriteSync
import moe.ouom.neriplayer.ui.screen.playlist.rememberFavoriteSongLookup
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

internal val LocalNowPlayingFavorite = compositionLocalOf<NowPlayingFavoriteState?> { null }

/** 网易云说明了拒绝原因时照实显示，否则提示检查登录和网络 */
internal fun Resources.neteaseFavoriteFailureText(reason: String?): String =
    if (reason == null) getString(CoreCommonR.string.favorite_netease_sync_failed)
    else getString(CoreCommonR.string.favorite_netease_sync_reason, reason)

internal data class NowPlayingFavoriteState(
    val liked: Boolean,
    val enabled: Boolean,
    val onRemoteClick: (() -> Unit)?,
    val showLocalSelection: (Boolean) -> Unit
) {
    fun onClick(
        song: SongItem?,
        context: Context,
        launchWithLocalSyncWarning: (SongItem?, Int, Boolean, () -> Unit) -> Unit,
        toggleLocalFavorite: () -> Unit
    ): () -> Unit = onRemoteClick ?: {
        if (song != null) {
            val willFav = nextFavoriteStateAfterTap(liked)
            launchWithLocalSyncWarning(
                song,
                CoreCommonR.string.favorite_add,
                shouldConfirmFavoriteSync(song, willFav, context)
            ) {
                showLocalSelection(willFav)
                toggleLocalFavorite()
            }
        }
    }
}

@Composable
internal fun rememberLocalOnlyNowPlayingFavorite(
    song: SongItem?,
    playbackSource: NowPlayingPlaybackSource
): NowPlayingFavoriteState {
    val playlists by playbackSource.playlistsFlow.collectAsStateWithLifecycle()
    val localPlaylistsReady by playbackSource.localPlaylistsReadyFlow.collectAsStateWithLifecycle()
    return rememberNowPlayingFavorite(song, playlists, localPlaylistsReady, remoteActionsEnabled = false) {}
}

@Composable
internal fun rememberNowPlayingFavorite(
    song: SongItem?,
    playlists: List<LocalPlaylist>,
    localPlaylistsReady: Boolean,
    remoteActionsEnabled: Boolean,
    onRemoteFailure: suspend (reason: String?) -> Unit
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
    onFailure: suspend (reason: String?) -> Unit
): NowPlayingNeteaseFavorite? {
    val sync = remember { AppContainer.neteaseFavoriteSync }
    val target by AppContainer.settingsRepo.favoriteTargetFlow.collectAsStateWithLifecycle(FavoriteTarget.LOCAL)
    val favorites by sync.favorites.collectAsStateWithLifecycle(null)
    val scope = rememberStorageSafeScope()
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
                val requested = !liked
                scope.launch {
                    val result = try {
                        // 远端状态未加载时会在 sync 内先刷新再应用本次点击
                        sync.setLiked(song, requested, visibleFavorites?.account)
                    } finally {
                        updating = false
                    }
                    if (result is NeteaseFavoriteWriteResult.Failed) onFailure(result.reason)
                }
            }
        }
    )
}
