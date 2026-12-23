package moe.ouom.neriplayer.ui.screen.server.album

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerCollectionKind
import moe.ouom.neriplayer.ui.screen.server.ServerSessionActions
import moe.ouom.neriplayer.ui.screen.server.ServerShareMenuItem
import moe.ouom.neriplayer.ui.screen.server.ServerSimilarSongs
import moe.ouom.neriplayer.ui.screen.server.playlist.ServerLibraryActions
import moe.ouom.neriplayer.ui.screen.server.playlist.ServerPlaylistDialogs
import moe.ouom.neriplayer.ui.screen.server.playlist.ServerPlaylistEditState
import moe.ouom.neriplayer.ui.screen.server.playlist.ServerPlaylistMenuItems
import moe.ouom.neriplayer.ui.screen.server.playlist.ServerStarMenuItem
import moe.ouom.neriplayer.ui.screen.server.playlist.ServerStarState
import moe.ouom.neriplayer.ui.screen.server.playlist.rememberServerLibraryActions
import moe.ouom.neriplayer.ui.screen.server.rememberServerSession
import moe.ouom.neriplayer.ui.screen.server.rememberServerSimilarSongs

/** 歌曲列表详情页里只有音乐服务器的集合才有的操作；模组歌单用同一个页面，但没有这些 */
internal class ServerCollectionTools(
    private val album: ServerAlbum,
    val library: ServerLibraryActions,
    val similarSongs: ServerSimilarSongs,
    val session: ServerSessionActions,
    private val playlist: ServerPlaylistEditState
) {
    /** 改名后先显示新名字，不等页面重新打开 */
    val title: String get() = playlist.title
    val canRemoveSongs: Boolean get() = playlist.editable
    // 菜单关掉再打开时还是同一个，上一次点击没有写完就不会再写一次
    private val star = ServerStarState({ AppContainer.subsonicRepository.editor.isStarred(album) },
        { starred, onResult -> library.star(album, starred, onResult) })

    fun removeSongs(songs: List<SongItem>) = library.remove(album, songs)

    @Composable
    fun MenuItems(onClose: () -> Unit) {
        ServerPlaylistMenuItems(playlist, onClose)
        if (album.kind == ServerCollectionKind.ALBUM) AlbumItems(onClose)
        if (album.kind.shareable) ServerShareMenuItem { onClose(); session.share(album) }
    }

    /** 只有真正的专辑能在服务器上收藏 */
    @Composable
    private fun AlbumItems(onClose: () -> Unit) {
        LaunchedEffect(star) { star.load() }
        ServerSimilarSongsMenuItem { onClose(); similarSongs.play(album) }
        ServerStarMenuItem(star, onClose)
    }

    @Composable
    fun Dialogs() = ServerPlaylistDialogs(playlist)
}

@Composable
internal fun rememberServerCollectionTools(
    album: ServerAlbum, snackbar: SnackbarHostState, onDeleted: () -> Unit
): ServerCollectionTools {
    val library = rememberServerLibraryActions(snackbar)
    val similarSongs = rememberServerSimilarSongs(snackbar)
    val session = rememberServerSession(snackbar)
    return remember(serverAlbumDetailKey(album), library, similarSongs, session) {
        ServerCollectionTools(album, library, similarSongs, session, ServerPlaylistEditState(
            album, { AppContainer.subsonicRepository.playlistAccess(album) }, library, onDeleted
        ))
    }
}
