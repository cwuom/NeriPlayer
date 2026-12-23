package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.song.playOrExplain
import moe.ouom.neriplayer.ui.navigation.modSongSourceRoute
import moe.ouom.neriplayer.ui.screen.mod.source.ModSongRows
import moe.ouom.neriplayer.ui.screen.mod.source.SongPageTools
import moe.ouom.neriplayer.ui.screen.playlist.rememberFavoriteSongLookup
import moe.ouom.neriplayer.ui.screen.tab.explore.rememberExploreSongActionHandlers

/** 放歌和排队要经过应用的播放入口。页面可能在导航图里，也可能在标签里，由主界面统一给好 */
internal class PageSongPlayer(
    val play: (songs: List<SongItem>, index: Int, sourceRoute: String) -> Unit,
    val playNow: (SongItem) -> Unit,
    val playNext: (SongItem) -> Unit,
    val playLast: (SongItem) -> Unit
)

internal val LocalPageSongPlayer = staticCompositionLocalOf<PageSongPlayer?> { null }

/** 有歌曲的页面才用得上，点击、菜单和收藏都与搜索结果里的一样 */
@Composable
internal fun rememberPageSongs(link: ModPageLink, snackbar: SnackbarHostState, offlineMode: Boolean): ModSongRows {
    val player = LocalPageSongPlayer.current
    val context = LocalContext.current
    val repository = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val playlists by repository.playlists.collectAsStateWithLifecycle()
    val ready by repository.initializationReadyFlow.collectAsStateWithLifecycle(initialValue = false)
    val favorites = rememberFavoriteSongLookup(playlists, context)
    val handlers = rememberExploreSongActionHandlers(repository, snackbar, ready)
    return remember(player, favorites, handlers, ready, offlineMode, link) {
        ModSongRows(favorites::contains, ready, offlineMode, SongPageTools(favorites, handlers::toggleFavorite, handlers::tell)) { song, songs, index ->
            handlers.rowActions(
                song, { playOrExplain(songs, index) { list, at -> player?.play?.invoke(list, at, modSongSourceRoute(link)) } }, { player?.playNow?.invoke(it) },
                { player?.playNext?.invoke(it) }, { player?.playLast?.invoke(it) }
            )
        }
    }
}
