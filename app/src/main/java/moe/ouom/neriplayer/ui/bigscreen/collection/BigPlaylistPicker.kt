package moe.ouom.neriplayer.ui.bigscreen.collection

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Add
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.launchLocalPlaylistMutation
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.bigscreen.component.BigForm
import moe.ouom.neriplayer.ui.bigscreen.component.BigFormField
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelState
import moe.ouom.neriplayer.ui.bigscreen.shell.BigEnvironment
import moe.ouom.neriplayer.ui.component.playlist.localPlaylistDisplayName
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 菜单里的一行，点开后选要加进哪个歌单 */
@Composable
internal fun BigAddToPlaylistRow(song: SongItem, screen: BigEnvironment, panels: BigPanelState) {
    val title = stringResource(CoreCommonR.string.playlist_add_to)
    BigOptionRow(title, icon = Icons.AutoMirrored.Rounded.PlaylistAdd, onClick = { panels.show(title) { BigPlaylistPicker(song, screen, panels) } })
}

@Composable
private fun ColumnScope.BigPlaylistPicker(song: SongItem, screen: BigEnvironment, panels: BigPanelState) {
    val scope = rememberStorageSafeScope()
    val repo = remember(screen.context) { LocalPlaylistRepository.getInstance(screen.context) }
    val saved by repo.playlists.collectAsStateWithLifecycle()
    val playlists = remember(saved, screen.context) { saved.filterNot { LocalFilesPlaylist.isSystemPlaylist(it, screen.context) } }
    var naming by remember { mutableStateOf(false) }
    fun addTo(name: String, add: suspend () -> BigAdded) {
        panels.close()
        scope.launchLocalPlaylistMutation("addToPlaylistFromTv", onResult = { result ->
            screen.tell(screen.context.getString(bigAddedMessage(result), result.getOrNull()?.playlist ?: name))
        }, mutation = add)
    }
    if (naming) return BigForm(
        fields = listOf(BigFormField("name", CoreCommonR.string.playlist_create_name)),
        submitLabel = stringResource(CoreCommonR.string.playlist_create),
        message = null
    ) { values ->
        val name = values.getValue("name").trim()
        addTo(name) { repo.createPlaylistWithSongs(name, listOf(song)).let { BigAdded(it.name, it.songs.size) } }
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item(key = "create") { BigOptionRow(stringResource(CoreCommonR.string.playlist_create), icon = Icons.Rounded.Add, onClick = { naming = true }) }
        items(playlists, key = { it.id }) { playlist ->
            val name = localPlaylistDisplayName(playlist)
            BigOptionRow(
                title = name,
                summary = pluralStringResource(AppR.plurals.library_song_count, playlist.songs.size, playlist.songs.size),
                onClick = { addTo(name) { BigAdded(name, repo.addSongsToPlaylistWithResult(playlist.id, listOf(song)).addedCount) } }
            )
        }
    }
}

/** 歌进了哪个歌单、真正加进去几首，已经在里面时是 0。重名时新建的歌单名字后面会多一个编号 */
internal class BigAdded(val playlist: String, val count: Int)

internal fun bigAddedMessage(result: Result<BigAdded>): Int = result.fold(
    onSuccess = { added -> if (added.count > 0) AppR.string.playlist_import_done_appended else CoreCommonR.string.server_playlist_already_added },
    onFailure = { CoreCommonR.string.server_action_failed }
)
