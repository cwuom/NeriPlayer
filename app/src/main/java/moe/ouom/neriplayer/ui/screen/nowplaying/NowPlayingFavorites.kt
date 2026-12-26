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
import moe.ouom.neriplayer.data.local.playlist.favorites.NeteaseFavoriteSync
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
    netease: NowPlayingNeteaseAccount = rememberNowPlayingNeteaseAccount(),
    onRemoteFailure: suspend (reason: String?) -> Unit
): NowPlayingFavoriteState {
    val lookup = rememberFavoriteSongLookup(playlists, LocalContext.current)
    val locallyLiked = remember(song, lookup) { song?.let(lookup::contains) == true }
    var localOverride by remember(song) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(playlists, song?.id) { localOverride = null }
    LaunchedEffect(locallyLiked) {
        if (localOverride == locallyLiked) localOverride = null
    }
    val state = NowPlayingFavoriteState(
        liked = localOverride ?: locallyLiked,
        enabled = localPlaylistsReady,
        onRemoteClick = null,
        showLocalSelection = { localOverride = it }
    )
    val neteaseId = remember(song) { song?.let(FavoritesPlaylist::originalNeteaseSongId) }
    if (!remoteActionsEnabled || song == null || neteaseId == null) return state
    return when (netease.target) {
        FavoriteTarget.LOCAL -> state
        FavoriteTarget.BOTH -> rememberFavoriteOnBothSides(song, state, netease) { reason ->
            localOverride = null
            onRemoteFailure(reason)
        }
        FavoriteTarget.NETEASE -> rememberNeteaseOnlyFavorite(song, neteaseId, state, netease, onRemoteFailure)
    }
}

/** 收藏目标、网易云账号里的收藏，和怎样改它们 */
internal class NowPlayingNeteaseAccount(
    val target: FavoriteTarget,
    val favorites: NeteaseFavoriteSync.FavoriteState?,
    val setLiked: suspend (song: SongItem, like: Boolean, account: Long?) -> NeteaseFavoriteWriteResult
)

@Composable
private fun rememberNowPlayingNeteaseAccount(): NowPlayingNeteaseAccount {
    val sync = remember { AppContainer.neteaseFavoriteSync }
    val target by AppContainer.settingsRepo.favoriteTargetFlow.collectAsStateWithLifecycle(FavoriteTarget.LOCAL)
    val favorites by sync.favorites.collectAsStateWithLifecycle(null)
    return NowPlayingNeteaseAccount(target, favorites, sync::setLiked)
}

/** 两边都存：红心只看本机，点下去就亮，网易云在后台跟上 */
@Composable
private fun rememberFavoriteOnBothSides(
    song: SongItem,
    local: NowPlayingFavoriteState,
    netease: NowPlayingNeteaseAccount,
    onFailure: suspend (reason: String?) -> Unit
): NowPlayingFavoriteState {
    val scope = rememberStorageSafeScope()
    return local.copy(onRemoteClick = {
        val requested = nextFavoriteStateAfterTap(local.liked)
        local.showLocalSelection(requested)
        scope.launch {
            val result = netease.setLiked(song, requested, netease.favorites?.account)
            if (result is NeteaseFavoriteWriteResult.Failed) onFailure(result.reason)
        }
    })
}

/** 只存网易云：先按点的显示，网易云没收下再退回去 */
@Composable
private fun rememberNeteaseOnlyFavorite(
    song: SongItem,
    neteaseId: Long,
    local: NowPlayingFavoriteState,
    netease: NowPlayingNeteaseAccount,
    onFailure: suspend (reason: String?) -> Unit
): NowPlayingFavoriteState {
    val scope = rememberStorageSafeScope()
    var sending by remember(song) { mutableStateOf<Boolean?>(null) }
    val liked = sending ?: (netease.favorites?.ids?.contains(neteaseId) == true)
    return local.copy(liked = liked, enabled = true, onRemoteClick = {
        if (sending == null) {
            val requested = nextFavoriteStateAfterTap(liked)
            sending = requested
            scope.launch {
                val result = try {
                    netease.setLiked(song, requested, netease.favorites?.account)
                } finally {
                    sending = null
                }
                if (result is NeteaseFavoriteWriteResult.Failed) onFailure(result.reason)
            }
        }
    })
}
