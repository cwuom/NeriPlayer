package moe.ouom.neriplayer.ui.screen.server.album

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.launchLocalPlaylistMutation
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.ui.component.playlist.PlaylistExportSheet
import moe.ouom.neriplayer.ui.component.playlist.ServerPlaylistExport
import moe.ouom.neriplayer.ui.component.playlist.rememberServerPlaylistTargets
import moe.ouom.neriplayer.ui.component.playlist.selection.SongsToAdd
import moe.ouom.neriplayer.ui.component.playlist.showPlaylistBatchExportAddedResult
import moe.ouom.neriplayer.ui.component.playlist.showPlaylistBatchExportCreatedResult
import moe.ouom.neriplayer.ui.screen.server.playlist.ServerLibraryActions
import moe.ouom.neriplayer.common.R as CoreCommonR

/** 写成了才调用 [SongsToAdd.onAdded]。[scope] 和 [libraryActions] 都由页面持有：面板一确认就关闭，用它自己的作用域会丢掉结果提示和撤销；[libraryActions] 为空时只列本机歌单 */
@Composable
internal fun ServerAlbumExportSheet(
    request: SongsToAdd,
    playlists: List<LocalPlaylist>,
    repository: LocalPlaylistRepository,
    snackbar: SnackbarHostState,
    scope: CoroutineScope,
    libraryActions: ServerLibraryActions? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val songs = request.songs
    val serverExport = libraryActions?.let { rememberServerPlaylistExport(request, it) }
    PlaylistExportSheet(
        title = stringResource(CoreCommonR.string.playlist_add_to),
        playlists = playlists.filterNot { LocalFilesPlaylist.isSystemPlaylist(it, context) },
        selectedCount = songs.size, onDismissRequest = onDismiss,
        createActionLabel = stringResource(CoreCommonR.string.playlist_create_and_add),
        confirmationTitle = stringResource(CoreCommonR.string.server_add_playlist_confirm_title),
        confirmationMessage = { name -> resources.getQuantityString(
            CoreCommonR.plurals.server_add_playlist_confirm_message, songs.size, songs.size, name
        ) },
        confirmActionLabel = stringResource(CoreCommonR.string.server_add_playlist_confirm_action),
        onCreateAndExport = { name ->
            scope.launchLocalPlaylistMutation(
                operation = "createPlaylistFromServerAlbum",
                onResult = {
                    scope.showPlaylistBatchExportCreatedResult(context, snackbar, repository, it)
                    if (it.isSuccess) request.onAdded()
                }
            ) { repository.createPlaylistWithSongs(name, songs) }
        },
        onExportToPlaylist = { playlist ->
            scope.launchLocalPlaylistMutation(
                operation = "addServerAlbumSongsToPlaylist",
                onResult = {
                    scope.showPlaylistBatchExportAddedResult(context, snackbar, repository, playlist.id, playlist.name, it)
                    if (it.isSuccess) request.onAdded()
                }
            ) { repository.addSongsToPlaylistWithResult(playlist.id, songs) }
        },
        server = serverExport
    )
}

@Composable
private fun rememberServerPlaylistExport(request: SongsToAdd, actions: ServerLibraryActions): ServerPlaylistExport? =
    rememberServerPlaylistTargets(request.songs)?.let { targets ->
        ServerPlaylistExport(
            targets,
            onCreate = { name -> actions.create(targets.profileId, name, request.songs, request.onAdded) },
            onAdd = { playlist -> actions.add(playlist, request.songs, request.onAdded) }
        )
    }
