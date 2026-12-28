package moe.ouom.neriplayer.ui.screen.playlist.detail

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.launchLocalPlaylistMutation
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.ui.component.playlist.showPlaylistBatchExportAddedResult
import moe.ouom.neriplayer.ui.component.playlist.showPlaylistBatchExportCreatedResult
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar

/** 远程歌单详情页把歌曲导出成新的本地歌单，结果用 snackbar 反馈。页面没有自己的 snackbar 时用全局提示。写成了才调用 [onAdded] */
internal fun CoroutineScope.launchExportToNewLocalPlaylist(
    operation: String,
    context: Context,
    snackbarHostState: SnackbarHostState?,
    repository: LocalPlaylistRepository,
    name: String,
    songs: List<SongItem>,
    onAdded: () -> Unit = {}
) {
    launchLocalPlaylistMutation(
        operation = operation,
        onResult = { result ->
            showPlaylistBatchExportCreatedResult(
                context = context,
                snackbarHostState = snackbarHostState,
                repository = repository,
                result = result
            )
            if (result.isSuccess) onAdded()
        }
    ) {
        repository.createPlaylistWithSongs(name, songs)
    }
}

/** 远程歌单详情页把歌曲追加到已有本地歌单，反馈与 [launchExportToNewLocalPlaylist] 相同 */
internal fun CoroutineScope.launchExportToLocalPlaylist(
    operation: String,
    context: Context,
    snackbarHostState: SnackbarHostState?,
    repository: LocalPlaylistRepository,
    target: LocalPlaylist,
    songs: List<SongItem>,
    onAdded: () -> Unit = {}
) {
    launchLocalPlaylistMutation(
        operation = operation,
        onResult = { result ->
            showPlaylistBatchExportAddedResult(
                context = context,
                snackbarHostState = snackbarHostState,
                repository = repository,
                targetPlaylistId = target.id,
                targetPlaylistName = target.name,
                result = result
            )
            if (result.isSuccess) onAdded()
        }
    ) {
        repository.addSongsToPlaylistWithResult(target.id, songs)
    }
}

/** 远程歌单详情页切换单曲收藏，成功后提示 [successMessage] */
internal fun CoroutineScope.launchToggleSongFavorite(
    operation: String,
    repository: LocalPlaylistRepository,
    snackbarHostState: SnackbarHostState,
    song: SongItem,
    isFavoriteSong: Boolean,
    successMessage: String
) {
    launchLocalPlaylistMutation(
        operation = operation,
        onResult = { result ->
            if (result.isSuccess) {
                launch {
                    snackbarHostState.showNeriSnackbar(successMessage)
                }
            }
        }
    ) {
        if (isFavoriteSong) {
            repository.removeFromFavorites(song)
        } else {
            repository.addToFavorites(song)
        }
    }
}
