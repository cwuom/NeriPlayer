package moe.ouom.neriplayer.ui.screen.server.playlist

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerPlaylistAccess
import moe.ouom.neriplayer.ui.component.overlay.DropdownMenuItem

internal enum class ServerPlaylistDialog { RENAME, DELETE }

/** 歌单详情页的编辑状态：改名后标题立即更新，公开状态以服务器读回的为准 */
internal class ServerPlaylistEditState(
    private val playlist: ServerAlbum,
    private val access: () -> ServerPlaylistAccess?,
    private val actions: ServerLibraryActions,
    private val onDeleted: () -> Unit
) {
    var title by mutableStateOf(playlist.name)
        private set
    var dialog by mutableStateOf<ServerPlaylistDialog?>(null)
    // 改成功了但还没读回新结果时，先用刚设的值。每次读回的都是新对象，内容和改之前一样也算读过了
    private var changedPublic by mutableStateOf<Pair<ServerPlaylistAccess?, Boolean>?>(null)

    val editable: Boolean get() = playlist.playlist && access()?.editable == true
    val isPublic: Boolean get() {
        val read = access()
        return changedPublic?.takeIf { it.first === read }?.second ?: (read?.public == true)
    }

    fun togglePublic() {
        val target = !isPublic
        actions.setPublic(playlist, target) { changedPublic = access() to target }
    }

    fun rename(name: String) {
        dialog = null
        actions.rename(playlist, name) { title = name }
    }

    fun delete() {
        dialog = null
        actions.delete(playlist, onDeleted)
    }
}

/** 只对能修改的歌单显示 */
@Composable
internal fun ServerPlaylistMenuItems(state: ServerPlaylistEditState, onClose: () -> Unit) {
    if (!state.editable) return
    DropdownMenuItem(
        text = { Text(stringResource(CoreCommonR.string.local_playlist_rename)) },
        leadingIcon = { Icon(Icons.Outlined.Edit, null) },
        onClick = { onClose(); state.dialog = ServerPlaylistDialog.RENAME }
    )
    DropdownMenuItem(
        text = {
            Text(stringResource(
                if (state.isPublic) CoreCommonR.string.server_playlist_make_private
                else CoreCommonR.string.server_playlist_make_public
            ))
        },
        leadingIcon = { Icon(if (state.isPublic) Icons.Outlined.Lock else Icons.Outlined.Public, null) },
        onClick = { onClose(); state.togglePublic() }
    )
    DropdownMenuItem(
        text = { Text(stringResource(CoreCommonR.string.local_playlist_delete)) },
        leadingIcon = { Icon(Icons.Outlined.Delete, null) },
        onClick = { onClose(); state.dialog = ServerPlaylistDialog.DELETE }
    )
}

@Composable
internal fun ServerPlaylistDialogs(state: ServerPlaylistEditState) {
    when (state.dialog) {
        ServerPlaylistDialog.RENAME -> ServerPlaylistNameDialog(state.title, state::rename) { state.dialog = null }
        ServerPlaylistDialog.DELETE -> ServerPlaylistDeleteDialog(state.title, state::delete) { state.dialog = null }
        null -> Unit
    }
}
