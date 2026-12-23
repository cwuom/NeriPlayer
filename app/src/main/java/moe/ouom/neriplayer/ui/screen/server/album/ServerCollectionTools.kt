package moe.ouom.neriplayer.ui.screen.server.album

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.ui.screen.server.playlist.ServerLibraryActions
import moe.ouom.neriplayer.ui.screen.server.playlist.ServerPlaylistDialogs
import moe.ouom.neriplayer.ui.screen.server.playlist.ServerPlaylistEditState
import moe.ouom.neriplayer.ui.screen.server.playlist.ServerPlaylistMenuItems
import moe.ouom.neriplayer.ui.screen.server.playlist.rememberServerLibraryActions

/** 歌曲列表详情页里只有音乐服务器的集合才有的操作；模组歌单用同一个页面，但没有这些 */
internal class ServerCollectionTools(
    private val album: ServerAlbum,
    val library: ServerLibraryActions,
    private val playlist: ServerPlaylistEditState
) {
    /** 改名后先显示新名字，不等页面重新打开 */
    val title: String get() = playlist.title
    val canRemoveSongs: Boolean get() = playlist.editable

    fun removeSongs(songs: List<SongItem>) = library.remove(album, songs)

    @Composable
    fun MenuItems(onClose: () -> Unit) {
        ServerPlaylistMenuItems(playlist, onClose)
    }

    @Composable
    fun Dialogs() = ServerPlaylistDialogs(playlist)
}

@Composable
internal fun rememberServerCollectionTools(
    album: ServerAlbum, snackbar: SnackbarHostState, onDeleted: () -> Unit
): ServerCollectionTools {
    val library = rememberServerLibraryActions(snackbar)
    return remember(serverAlbumDetailKey(album), library) {
        ServerCollectionTools(album, library, ServerPlaylistEditState(
            album, { AppContainer.subsonicRepository.playlistAccess(album) }, library, onDeleted
        ))
    }
}
