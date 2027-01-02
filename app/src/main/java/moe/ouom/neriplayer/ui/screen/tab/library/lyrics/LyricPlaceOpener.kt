package moe.ouom.neriplayer.ui.screen.tab.library.lyrics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import moe.ouom.neriplayer.data.local.lyrics.LyricPlace
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.toBiliPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.toNeteaseAlbum
import moe.ouom.neriplayer.ui.viewmodel.tab.toNeteasePlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.toYouTubeMusicPlaylist

/** 打开歌所在的歌单。给出要执行的动作，打不开的歌单返回空 */
internal typealias LyricPlaceOpener = (LyricPlace) -> (() -> Unit)?

/** 由媒体库页面提供，和 [LocalPlayLyricHits] 一样不再逐层传参数 */
internal val LocalLyricPlaceOpener = compositionLocalOf<LyricPlaceOpener?> { null }

/** 先做 [before] 再打开歌单 */
internal fun LyricPlaceOpener.after(before: () -> Unit): LyricPlaceOpener = { place ->
    this(place)?.let { open -> { before(); open() } }
}

/** 有自己的页面、能从歌词结果打开的收藏 */
internal val FavoritePlaylist.hasLyricPlacePage: Boolean
    get() = when (source) {
        LyricPlace.NETEASE, SOURCE_NETEASE_ALBUM, SOURCE_BILI -> true
        SOURCE_YOUTUBE_MUSIC -> toYouTubeMusicPlaylist() != null
        else -> false
    }

/** 媒体库里打开各种歌单的回调 */
internal class LyricPlacePages(
    val local: (LocalPlaylist) -> Unit,
    val neteasePlaylist: (PlaylistSummary) -> Unit,
    val neteaseAlbum: (AlbumSummary) -> Unit,
    val youTubeMusic: (YouTubeMusicPlaylist) -> Unit,
    val bili: (BiliPlaylist) -> Unit
) {
    fun opening(place: LyricPlace, playlists: List<LocalPlaylist>, favorite: FavoritePlaylist?): (() -> Unit)? = when (place.source) {
        LyricPlace.LOCAL -> playlists.firstOrNull { it.id == place.id }?.let { { local(it) } }
        // 没收藏过、只是打开时缓存下来的网易云歌单，编号就够打开了
        LyricPlace.NETEASE -> {
            { neteasePlaylist(favorite?.toNeteasePlaylist() ?: PlaylistSummary(place.id, place.name, "", 0, 0)) }
        }
        SOURCE_NETEASE_ALBUM -> favorite?.let { { neteaseAlbum(it.toNeteaseAlbum()) } }
        SOURCE_YOUTUBE_MUSIC -> favorite?.toYouTubeMusicPlaylist()?.let { { youTubeMusic(it) } }
        SOURCE_BILI -> favorite?.let { { bili(it.toBiliPlaylist()) } }
        else -> null
    }
}

@Composable
internal fun rememberLyricPlaceOpener(playlists: List<LocalPlaylist>, pages: LyricPlacePages): LyricPlaceOpener {
    val context = LocalContext.current
    val currentPlaylists by rememberUpdatedState(playlists)
    val currentPages by rememberUpdatedState(pages)
    return remember(context) {
        { place ->
            val favorite = place.source?.let { FavoritePlaylistRepository.getInstance(context).getFavorite(place.id, it) }
            currentPages.opening(place, currentPlaylists, favorite)
        }
    }
}

private const val SOURCE_NETEASE_ALBUM = "neteaseAlbum"
private const val SOURCE_YOUTUBE_MUSIC = "youtubeMusic"
private const val SOURCE_BILI = "bili"
