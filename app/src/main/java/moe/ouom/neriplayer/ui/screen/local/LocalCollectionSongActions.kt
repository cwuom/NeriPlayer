package moe.ouom.neriplayer.ui.screen.local

import android.content.Context
import android.content.res.Resources
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.launchLocalPlaylistMutation
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 歌曲菜单里的收藏和分享，结果用页面自己的提示条告知 */
internal class LocalCollectionSongActions(
    private val context: Context,
    private val resources: Resources,
    private val repository: LocalPlaylistRepository,
    private val snackbar: SnackbarHostState,
    private val scope: CoroutineScope
) {
    /** 正在写入的歌曲，写完之前按钮不再响应 */
    var busyFavorites by mutableStateOf(emptySet<String>())
        private set

    fun toggleFavorite(song: SongItem) {
        val key = song.stableKey()
        if (key in busyFavorites) return
        busyFavorites = busyFavorites + key
        scope.launchLocalPlaylistMutation(
            operation = "toggleLocalLibraryFavorite",
            onResult = { result ->
                busyFavorites = busyFavorites - key
                scope.launch {
                    snackbar.showNeriSnackbar(resources.getString(result.fold(
                        onSuccess = { if (it) CoreCommonR.string.favorite_added else CoreCommonR.string.favorite_removed },
                        onFailure = { CoreCommonR.string.server_action_failed }
                    )))
                }
            }
        ) {
            val saved = FavoritesPlaylist.firstOrNull(repository.playlists.value, context)
                ?.songs?.any { FavoritesPlaylist.matchesSong(it, song) } == true
            if (saved) repository.removeFromFavorites(song) else repository.addToFavorites(song)
            !saved
        }
    }

    fun share(song: SongItem) {
        scope.launch {
            val shared = runCatching { LocalMediaSupport.shareSongFile(context, song) }.getOrElse { false }
            if (!shared) snackbar.showNeriSnackbar(resources.getString(CoreCommonR.string.local_song_share_failed))
        }
    }
}

@Composable
internal fun rememberLocalCollectionSongActions(
    repository: LocalPlaylistRepository,
    snackbar: SnackbarHostState
): LocalCollectionSongActions {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberStorageSafeScope()
    return remember(context, resources, repository, snackbar) {
        LocalCollectionSongActions(context, resources, repository, snackbar, scope)
    }
}
