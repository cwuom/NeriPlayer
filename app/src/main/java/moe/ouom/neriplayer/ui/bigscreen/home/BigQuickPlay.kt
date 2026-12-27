package moe.ouom.neriplayer.ui.bigscreen.home

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem

/** 一按就能随机播放的一批歌 */
internal class BigQuickPlay(@param:StringRes val labelRes: Int, val songs: List<SongItem>)

/** 有喜欢的歌就放喜欢的，没有就放本机的 */
@Composable
internal fun rememberBigQuickPlay(): BigQuickPlay? {
    val context = LocalContext.current
    val repo = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val playlists by repo.playlists.collectAsStateWithLifecycle()
    val library by AppContainer.localLibraryRepo.snapshot.collectAsStateWithLifecycle()
    return remember(playlists, library, context) {
        val favorites = FavoritesPlaylist.firstOrNull(playlists, context)?.songs.orEmpty()
        bigQuickPlay(favorites, local = library?.albums.orEmpty().flatMap { it.songs })
    }
}

internal fun bigQuickPlay(favorites: List<SongItem>, local: List<SongItem>): BigQuickPlay? = when {
    favorites.isNotEmpty() -> BigQuickPlay(AppR.string.tv_shuffle_favorites, favorites)
    local.isNotEmpty() -> BigQuickPlay(AppR.string.tv_shuffle_local, local)
    else -> null
}
