package moe.ouom.neriplayer.ui.screen.server.playlist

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
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.launchLocalPlaylistMutation
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 把服务器歌曲加入或移出「我喜欢的音乐」并提示结果；同一首处理完之前不重复提交 */
internal class ServerSongFavorites(
    private val scope: CoroutineScope,
    private val context: Context,
    private val resources: Resources,
    private val repository: LocalPlaylistRepository,
    private val snackbar: SnackbarHostState
) {
    var busyKeys by mutableStateOf(emptySet<String>())
        private set

    fun toggle(song: SongItem) {
        val key = song.stableKey()
        if (key in busyKeys) return
        busyKeys = busyKeys + key
        scope.launchLocalPlaylistMutation(
            operation = "toggleServerSongFavorite",
            onResult = { result ->
                busyKeys = busyKeys - key
                scope.launch {
                    snackbar.showNeriSnackbar(resources.getString(result.fold(
                        onSuccess = { added -> if (added) CoreCommonR.string.favorite_added else CoreCommonR.string.favorite_removed },
                        onFailure = { CoreCommonR.string.server_action_failed }
                    )))
                }
            }
        ) {
            val wasFavorite = FavoritesPlaylist.firstOrNull(repository.playlists.value, context)
                ?.songs?.any { it.sameIdentityAs(song) } == true
            if (wasFavorite) repository.removeFromFavorites(song) else repository.addToFavorites(song)
            !wasFavorite
        }
    }
}

@Composable
internal fun rememberServerSongFavorites(repository: LocalPlaylistRepository, snackbar: SnackbarHostState): ServerSongFavorites {
    val scope = rememberStorageSafeScope()
    val context = LocalContext.current
    val resources = LocalResources.current
    return remember(scope, context, resources, repository, snackbar) {
        ServerSongFavorites(scope, context, resources, repository, snackbar)
    }
}
