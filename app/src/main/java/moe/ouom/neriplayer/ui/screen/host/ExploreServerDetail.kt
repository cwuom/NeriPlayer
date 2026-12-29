package moe.ouom.neriplayer.ui.screen.host

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.ui.screen.mod.source.LocalModPlaylistOpener
import moe.ouom.neriplayer.ui.screen.mod.source.ModPlaylistDetailScreen
import moe.ouom.neriplayer.ui.screen.podcast.LocalPodcastOpener
import moe.ouom.neriplayer.ui.screen.podcast.PodcastOpener
import moe.ouom.neriplayer.ui.screen.podcast.recordPodcastOpen
import moe.ouom.neriplayer.ui.screen.server.album.ServerAlbumDetailScreen
import moe.ouom.neriplayer.ui.screen.server.artist.ServerArtistDetailScreen

@Composable
internal fun ExploreDetailOpeners(
    onOpen: (ExploreSelectedItem) -> Unit, onPlay: (List<SongItem>, Int) -> Unit, content: @Composable () -> Unit
) {
    val open by rememberUpdatedState(onOpen)
    val play by rememberUpdatedState(onPlay)
    val playlists = remember { { playlist: ModPlaylist -> open(ExploreSelectedItem.Server.ModSongs(playlist)) } }
    val podcasts = remember {
        PodcastOpener({ recordPodcastOpen(it); open(ExploreSelectedItem.NeteasePodcast(it)) }, { songs, index -> play(songs, index) })
    }
    CompositionLocalProvider(LocalModPlaylistOpener provides playlists, LocalPodcastOpener provides podcasts, content = content)
}

/** 探索页里服务器专辑、歌手和模组歌单的详情，与资料库入口共用同一套详情页 */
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
        is ExploreSelectedItem.Server.ModSongs -> ModPlaylistDetailScreen(detail.playlist, onBack, onSongClick, offlineMode)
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
                onAlbumClick = { album -> onOpen(ExploreSelectedItem.Server.ArtistAlbum(detail, album)) },
                onArtistClick = { artist -> onOpen(ExploreSelectedItem.Server.Artist(artist, parent = detail)) },
                offlineMode = offlineMode
            )
        }
    }
}
