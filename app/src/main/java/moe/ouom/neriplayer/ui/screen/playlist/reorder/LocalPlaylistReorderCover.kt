package moe.ouom.neriplayer.ui.screen.playlist.reorder

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.ui.util.PlaylistCoverSongSnapshot

@Composable
internal fun rememberLocalPlaylistReorderCoverPlaylist(
    playlist: LocalPlaylist,
    displayedSongs: List<SongItem>,
    freezeOrder: Boolean
): LocalPlaylist {
    // 仅忽略持拖和等待保存期间的纯排序，成员或歌曲信息变化仍需更新封面
    val songContents = if (freezeOrder) {
        remember(displayedSongs) { displayedSongs.groupingBy { it }.eachCount() }
    } else {
        null
    }
    val displayOrder = displayedSongs.takeUnless { freezeOrder }
    return remember(playlist, freezeOrder, songContents, displayOrder) {
        playlist.copy(songs = PlaylistCoverSongSnapshot(displayedSongs))
    }
}
