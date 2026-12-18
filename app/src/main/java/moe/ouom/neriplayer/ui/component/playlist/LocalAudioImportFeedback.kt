package moe.ouom.neriplayer.ui.component.playlist

import android.content.Context
import androidx.compose.material3.SnackbarDuration
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.runLocalPlaylistMutationSafely
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.local.LocalAudioImportResult
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.viewmodel.playlist.LocalAudioImportUiResult

/** 扫描和导入结束时用户可能已经换了页面，提示都走全局反馈 */
internal fun showLocalAudioScanResult(context: Context, result: LocalAudioImportResult) {
    if (!result.completed) {
        AppFeedback.show(context, context.getString(CoreCommonR.string.local_playlist_scan_preserve_existing))
    } else if (result.failedCount > 0) {
        AppFeedback.show(
            context,
            context.resources.getQuantityString(AppR.plurals.download_scan_failed, result.failedCount, result.failedCount)
        )
    }
}

internal fun showLocalAudioImportResult(
    context: Context,
    repository: LocalPlaylistRepository,
    result: LocalAudioImportUiResult
) {
    val resources = context.resources
    val added = result.addedSongs
    when {
        added.isNotEmpty() -> showUndoableImport(
            context = context,
            message = resources.getQuantityString(AppR.plurals.local_playlist_import_audio_success, added.size, added.size),
            undone = context.getString(AppR.string.local_audio_import_undone),
            undoFailed = context.getString(AppR.string.local_audio_import_undo_failed)
        ) {
            repository.removeSongsFromPlaylistByIdentity(LocalFilesPlaylist.SYSTEM_ID, added)
            true
        }
        result.failedCount > 0 -> AppFeedback.show(
            context,
            resources.getQuantityString(
                AppR.plurals.local_playlist_import_audio_failed, result.failedCount, result.failedCount
            )
        )
        else -> AppFeedback.show(context, context.getString(CoreCommonR.string.local_playlist_import_audio_no_new))
    }
}

/** [target] 为空表示为这些歌曲新建了一个歌单 */
internal fun showLocalAudioPlaylistAddResult(
    context: Context,
    repository: LocalPlaylistRepository,
    result: LocalAudioImportUiResult,
    target: LocalPlaylist?
) {
    val playlist = result.createdPlaylist ?: target
    if (result.failedCount > 0 || playlist == null) {
        AppFeedback.show(context, context.getString(CoreCommonR.string.playlist_export_failed))
        return
    }
    val added = result.addedSongs
    if (added.isEmpty()) {
        AppFeedback.show(context, context.getString(CoreCommonR.string.local_playlist_add_scanned_no_new))
        return
    }
    showUndoableImport(
        context = context,
        message = context.resources.getQuantityString(
            AppR.plurals.playlist_batch_export_success, added.size, added.size, playlist.name
        ),
        undone = context.getString(CoreCommonR.string.playlist_batch_export_undone, playlist.name),
        undoFailed = context.getString(CoreCommonR.string.playlist_batch_export_undo_failed)
    ) {
        if (result.createdPlaylist != null) {
            repository.deletePlaylist(playlist.id)
        } else {
            repository.removeSongsFromPlaylistByIdentity(playlist.id, added)
            true
        }
    }
}

private fun showUndoableImport(
    context: Context,
    message: String,
    undone: String,
    undoFailed: String,
    undo: suspend () -> Boolean
) {
    AppFeedback.showWithAction(
        context = context,
        message = message,
        actionLabel = context.getString(CoreCommonR.string.playlist_batch_export_undo),
        duration = SnackbarDuration.Long
    ) {
        val succeeded = runLocalPlaylistMutationSafely("undoLocalAudioImport", undo).getOrDefault(false)
        AppFeedback.show(context, if (succeeded) undone else undoFailed)
    }
}
