package moe.ouom.neriplayer.ui.screen.local

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.launchLocalPlaylistMutation
import moe.ouom.neriplayer.data.local.playlist.runLocalPlaylistMutationSafely
import moe.ouom.neriplayer.data.local.refresh.LocalLibraryRemoval
import moe.ouom.neriplayer.data.local.refresh.LocalLibraryRemover
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledAlertDialog as AlertDialog
import moe.ouom.neriplayer.ui.component.overlay.DialogMessage
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.haptic.HapticIconButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton

/** 多选之后的移除按钮；[scope] 要比选择状态活得久，确认后会马上退出多选 */
@Composable
internal fun LocalLibraryRemovalAction(
    collection: LocalSongCollection,
    selectedSongs: List<SongItem>,
    repository: LocalPlaylistRepository,
    scope: CoroutineScope,
    onConfirmed: () -> Unit
) {
    val context = LocalContext.current
    var confirming by remember { mutableStateOf(false) }
    HapticIconButton(onClick = { confirming = true }, enabled = selectedSongs.isNotEmpty()) {
        Icon(Icons.Filled.Delete, contentDescription = stringResource(AppR.string.local_library_remove))
    }
    if (!confirming || selectedSongs.isEmpty()) return
    AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text(stringResource(AppR.string.local_library_remove)) },
        text = {
            DialogMessage(pluralStringResource(AppR.plurals.local_library_remove_confirm, selectedSongs.size, selectedSongs.size))
        },
        confirmButton = {
            HapticTextButton(
                onClick = {
                    confirming = false
                    scope.launchLocalPlaylistMutation(
                        operation = "removeFromLocalLibrary",
                        onResult = { showLocalLibraryRemoval(context, it) }
                    ) {
                        LocalLibraryRemover(repository).remove(selectedSongs, stopScanningOf(collection, selectedSongs))
                    }
                    onConfirmed()
                }
            ) { Text(stringResource(AppR.string.local_library_remove_action)) }
        },
        dismissButton = {
            HapticTextButton(onClick = { confirming = false }) { Text(stringResource(CoreCommonR.string.action_cancel)) }
        }
    )
}

/**
 * 移除整个文件夹前的确认，列表里长按和文件夹页的菜单共用
 *
 * 确认后列表里的这一行、打开着的文件夹页都会消失，移除不能跟着它们的协程作用域一起取消
 */
@Composable
internal fun LocalFolderRemovalDialog(
    path: String,
    name: String,
    songCount: Int,
    onDismiss: () -> Unit,
    onConfirmed: () -> Unit = {},
    removeFolder: (Context, String) -> Unit = ::removeLocalFolder
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(AppR.string.local_library_remove)) },
        text = { DialogMessage(pluralStringResource(AppR.plurals.local_folder_remove_confirm, songCount, songCount, name)) },
        confirmButton = {
            HapticTextButton(
                onClick = {
                    removeFolder(context, path)
                    onDismiss()
                    onConfirmed()
                }
            ) { Text(stringResource(AppR.string.local_library_remove_action)) }
        },
        dismissButton = {
            HapticTextButton(onClick = onDismiss) { Text(stringResource(CoreCommonR.string.action_cancel)) }
        }
    )
}

private fun removeLocalFolder(context: Context, path: String) {
    val songs = AppContainer.localLibraryRepo.snapshot.value?.folders?.find(path)?.allSongs().orEmpty()
    AppContainer.launchBackgroundIo {
        val result = runLocalPlaylistMutationSafely("removeFolderFromLocalLibrary") {
            LocalLibraryRemover(LocalPlaylistRepository.getInstance(context)).remove(songs) {
                AppContainer.localLibraryAutoRefresh.forgetFolder(path)
            }
        }
        showLocalLibraryRemoval(context, result)
    }
}

/** 只选了一部分歌曲时文件夹还留着，继续自动扫描 */
private fun stopScanningOf(
    collection: LocalSongCollection,
    selectedSongs: List<SongItem>
): (suspend () -> (suspend () -> Unit))? {
    val folder = collection.folderPath?.takeIf { selectedSongs.size == collection.songs.size } ?: return null
    return { AppContainer.localLibraryAutoRefresh.forgetFolder(folder) }
}

private fun showLocalLibraryRemoval(context: Context, result: Result<LocalLibraryRemoval>) {
    val resources = context.resources
    val removal = result.getOrElse {
        AppFeedback.show(context, context.getString(CoreCommonR.string.local_playlist_delete_songs_failed))
        return
    }
    val count = removal.removedCount
    if (count == 0) {
        AppFeedback.show(context, context.getString(AppR.string.local_library_remove_from_playlists))
        return
    }
    AppFeedback.showWithAction(
        context = context,
        message = if (removal.stillListedCount > 0) {
            resources.getQuantityString(
                AppR.plurals.local_library_removed_still_listed, count, count, removal.stillListedCount
            )
        } else {
            resources.getQuantityString(AppR.plurals.local_library_removed, count, count)
        },
        actionLabel = context.getString(CoreCommonR.string.playlist_batch_export_undo),
        duration = SnackbarDuration.Long
    ) {
        val restored = runLocalPlaylistMutationSafely("undoLocalLibraryRemoval", removal.undo).getOrDefault(false)
        AppFeedback.show(
            context,
            if (restored) {
                resources.getQuantityString(AppR.plurals.local_playlist_delete_songs_undone, count, count)
            } else {
                context.getString(CoreCommonR.string.local_playlist_delete_songs_undo_failed)
            }
        )
    }
}
