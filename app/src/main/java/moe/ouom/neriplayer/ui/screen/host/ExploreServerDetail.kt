package moe.ouom.neriplayer.ui.screen.host

import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.SaveableStateHolder
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.screen.server.album.ServerAlbumDetailScreen
import moe.ouom.neriplayer.ui.screen.server.artist.ServerArtistDetailScreen

/** 探索页里服务器专辑和歌手的详情，与资料库入口共用同一套详情页 */
@Composable
internal fun ExploreServerDetail(
    detail: ExploreSelectedItem.Server,
    stateHolder: SaveableStateHolder,
    onOpen: (ExploreSelectedItem.Server) -> Unit,
    onBack: () -> Unit,
    onSongClick: (List<SongItem>, Int) -> Unit,
    offlineMode: Boolean
) {
    when (detail) {
        is ExploreSelectedItem.Server.Album -> ServerAlbumDetailScreen(
            album = detail.album,
            onBack = onBack,
            onSongClick = onSongClick,
            offlineMode = offlineMode
        )
        is ExploreSelectedItem.Server.ArtistAlbum -> ServerAlbumDetailScreen(
            album = detail.album,
            onBack = onBack,
            onSongClick = onSongClick,
            offlineMode = offlineMode
        )
        // 从专辑返回时保留歌手页的搜索词和滚动位置
        is ExploreSelectedItem.Server.Artist -> stateHolder.SaveableStateProvider(detail.contentKey) {
            ServerArtistDetailScreen(
                artist = detail.artist,
                onBack = onBack,
                onAlbumClick = { album -> onOpen(ExploreSelectedItem.Server.ArtistAlbum(detail.artist, album)) },
                offlineMode = offlineMode
            )
        }
    }
}
