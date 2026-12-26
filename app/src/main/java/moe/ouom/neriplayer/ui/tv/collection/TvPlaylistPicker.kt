package moe.ouom.neriplayer.ui.tv.collection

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
import moe.ouom.neriplayer.ui.component.playlist.localPlaylistDisplayName
import moe.ouom.neriplayer.ui.tv.component.TvForm
import moe.ouom.neriplayer.ui.tv.component.TvFormField
import moe.ouom.neriplayer.ui.tv.component.TvOptionRow
import moe.ouom.neriplayer.ui.tv.component.TvPanelState
import moe.ouom.neriplayer.ui.tv.shell.TvEnvironment
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 菜单里的一行，点开后选要加进哪个歌单 */
@Composable
internal fun TvAddToPlaylistRow(song: SongItem, tv: TvEnvironment, panels: TvPanelState) {
    val title = stringResource(CoreCommonR.string.playlist_add_to)
    TvOptionRow(title, icon = Icons.AutoMirrored.Rounded.PlaylistAdd, onClick = { panels.show(title) { TvPlaylistPicker(song, tv, panels) } })
}

@Composable
private fun ColumnScope.TvPlaylistPicker(song: SongItem, tv: TvEnvironment, panels: TvPanelState) {
    val scope = rememberStorageSafeScope()
    val repo = remember(tv.context) { LocalPlaylistRepository.getInstance(tv.context) }
    val saved by repo.playlists.collectAsStateWithLifecycle()
    val playlists = remember(saved, tv.context) { saved.filterNot { LocalFilesPlaylist.isSystemPlaylist(it, tv.context) } }
    var naming by remember { mutableStateOf(false) }
    fun addTo(name: String, add: suspend () -> TvAdded) {
        panels.close()
        scope.launchLocalPlaylistMutation("addToPlaylistFromTv", onResult = { result ->
            tv.tell(tv.context.getString(tvAddedMessage(result), result.getOrNull()?.playlist ?: name))
        }, mutation = add)
    }
    if (naming) return TvForm(
        fields = listOf(TvFormField("name", CoreCommonR.string.playlist_create_name)),
        submitLabel = stringResource(CoreCommonR.string.playlist_create),
        message = null
    ) { values ->
        val name = values.getValue("name").trim()
        addTo(name) { repo.createPlaylistWithSongs(name, listOf(song)).let { TvAdded(it.name, it.songs.size) } }
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item(key = "create") { TvOptionRow(stringResource(CoreCommonR.string.playlist_create), icon = Icons.Rounded.Add, onClick = { naming = true }) }
        items(playlists, key = { it.id }) { playlist ->
            val name = localPlaylistDisplayName(playlist)
            TvOptionRow(
                title = name,
                summary = pluralStringResource(AppR.plurals.library_song_count, playlist.songs.size, playlist.songs.size),
                onClick = { addTo(name) { TvAdded(name, repo.addSongsToPlaylistWithResult(playlist.id, listOf(song)).addedCount) } }
            )
        }
    }
}

/** 歌进了哪个歌单、真正加进去几首，已经在里面时是 0。重名时新建的歌单名字后面会多一个编号 */
internal class TvAdded(val playlist: String, val count: Int)

internal fun tvAddedMessage(result: Result<TvAdded>): Int = result.fold(
    onSuccess = { added -> if (added.count > 0) AppR.string.playlist_import_done_appended else CoreCommonR.string.server_playlist_already_added },
    onFailure = { CoreCommonR.string.server_action_failed }
)
