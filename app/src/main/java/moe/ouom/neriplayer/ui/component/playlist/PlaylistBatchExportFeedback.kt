package moe.ouom.neriplayer.ui.component.playlist

import android.content.Context
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongAddResult
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.local.playlist.runLocalPlaylistMutationSafely
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.R as AppR

/** 批量导出的结果提示；[SnackbarHostState] 传 null 表示所在页面没有自己的提示位置，改走全局反馈 */
internal fun CoroutineScope.showPlaylistBatchExportCreatedResult(
    context: Context,
    snackbarHostState: SnackbarHostState?,
    repository: LocalPlaylistRepository,
    result: Result<LocalPlaylist>
) {
    result.onSuccess { playlist ->
        showPlaylistBatchExportCreatedPlaylist(
            context = context,
            snackbarHostState = snackbarHostState,
            repository = repository,
            playlist = playlist
        )
    }.onFailure {
        showPlaylistBatchExportFailure(context, snackbarHostState)
    }
}

/** 一次新建了几个歌单，撤销时一起去掉 */
internal fun CoroutineScope.showPlaylistsCreatedResult(
    context: Context,
    snackbarHostState: SnackbarHostState?,
    repository: LocalPlaylistRepository,
    result: Result<List<LocalPlaylist>>
) {
    val playlists = result.getOrElse { return showPlaylistBatchExportFailure(context, snackbarHostState) }
    playlists.singleOrNull()?.let { return showPlaylistBatchExportCreatedPlaylist(context, snackbarHostState, repository, it) }
    showUndoableExport(
        context = context,
        snackbarHostState = snackbarHostState,
        message = context.resources.getQuantityString(CoreCommonR.plurals.local_roaming_saved, playlists.size, playlists.size),
        undoneMessage = context.getString(AppR.string.playlist_history_result_done),
        undoOperation = { playlists.map { repository.undoCreatedPlaylist(it) }.all { it } }
    )
}

internal fun CoroutineScope.showPlaylistBatchExportAddedResult(
    context: Context,
    snackbarHostState: SnackbarHostState?,
    repository: LocalPlaylistRepository,
    targetPlaylistId: Long,
    targetPlaylistName: String,
    result: Result<LocalPlaylistSongAddResult>
) {
    result.onSuccess { addResult ->
        showPlaylistBatchExportAddedSongs(
            context = context,
            snackbarHostState = snackbarHostState,
            repository = repository,
            targetPlaylistId = targetPlaylistId,
            targetPlaylistName = targetPlaylistName,
            addedSongs = addResult.addedSongs
        )
    }.onFailure {
        showPlaylistBatchExportFailure(context, snackbarHostState)
    }
}

internal fun CoroutineScope.showPlaylistBatchExportCreatedPlaylist(
    context: Context,
    snackbarHostState: SnackbarHostState?,
    repository: LocalPlaylistRepository,
    playlist: LocalPlaylist
) {
    showPlaylistBatchExportSnackbar(
        context = context,
        snackbarHostState = snackbarHostState,
        targetPlaylistName = playlist.name,
        addedSongs = playlist.songs.toList(),
        undoOperation = { repository.undoCreatedPlaylist(playlist) }
    )
}

internal fun CoroutineScope.showPlaylistBatchExportAddedSongs(
    context: Context,
    snackbarHostState: SnackbarHostState?,
    repository: LocalPlaylistRepository,
    targetPlaylistId: Long,
    targetPlaylistName: String,
    addedSongs: List<SongItem>
) {
    val undoSongs = addedSongs.toList()
    showPlaylistBatchExportSnackbar(
        context = context,
        snackbarHostState = snackbarHostState,
        targetPlaylistName = targetPlaylistName,
        addedSongs = undoSongs,
        // 歌单里一首都没少就不能说已经撤销：歌可能在这期间移除后又加过，或别的设备也加了
        undoOperation = { undoSongs.isEmpty() || repository.undoAddedSongs(targetPlaylistId, undoSongs) }
    )
}

internal fun CoroutineScope.showPlaylistBatchExportFailure(
    context: Context,
    snackbarHostState: SnackbarHostState?
) {
    val message = context.getString(CoreCommonR.string.playlist_export_failed)
    if (snackbarHostState == null) {
        // 没有写成时选歌的面板可能还开着，应用的提示条会被它挡住
        AppFeedback.show(context, message, preferSnackbar = false)
    } else {
        launch { snackbarHostState.showNeriSnackbar(message) }
    }
}

private fun CoroutineScope.showPlaylistBatchExportSnackbar(
    context: Context,
    snackbarHostState: SnackbarHostState?,
    targetPlaylistName: String,
    addedSongs: List<SongItem>,
    undoOperation: suspend () -> Boolean
) = showUndoableExport(
    context = context,
    snackbarHostState = snackbarHostState,
    message = context.resources.getQuantityString(
        AppR.plurals.playlist_batch_export_success,
        addedSongs.size,
        addedSongs.size,
        targetPlaylistName
    ),
    undoneMessage = context.getString(CoreCommonR.string.playlist_batch_export_undone, targetPlaylistName),
    undoOperation = undoOperation
)

private fun CoroutineScope.showUndoableExport(
    context: Context,
    snackbarHostState: SnackbarHostState?,
    message: String,
    undoneMessage: String,
    undoOperation: suspend () -> Boolean
) {
    val undoLabel = context.getString(CoreCommonR.string.playlist_batch_export_undo)
    if (snackbarHostState == null) {
        AppFeedback.showWithAction(context = context, message = message, actionLabel = undoLabel) {
            AppFeedback.show(context, undoPlaylistBatchExport(context, undoneMessage, undoOperation))
        }
        return
    }
    launch {
        val result = snackbarHostState.showNeriSnackbar(
            message = message,
            actionLabel = undoLabel,
            withDismissAction = true,
            duration = SnackbarDuration.Long
        )
        if (result != SnackbarResult.ActionPerformed) return@launch
        snackbarHostState.showNeriSnackbar(undoPlaylistBatchExport(context, undoneMessage, undoOperation))
    }
}

/** 返回撤销结果的提示文字 */
private suspend fun undoPlaylistBatchExport(
    context: Context,
    undoneMessage: String,
    undoOperation: suspend () -> Boolean
): String {
    val undone = runLocalPlaylistMutationSafely("undoPlaylistBatchExport", undoOperation).getOrDefault(false)
    return if (undone) undoneMessage else context.getString(CoreCommonR.string.playlist_batch_export_undo_failed)
}
