package moe.ouom.neriplayer.ui.viewmodel

import androidx.annotation.StringRes
import moe.ouom.neriplayer.api.sync.github.GitHubRateLimitException
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.sync.archive.budget.SyncArchiveCapacityException
import moe.ouom.neriplayer.data.model.sync.SyncResult
import moe.ouom.neriplayer.data.model.sync.SyncResultMessage
import moe.ouom.neriplayer.ui.i18n.UiText

internal fun syncResultText(result: SyncResult, webDav: Boolean): UiText {
    val pending = result.pendingRenames
    // 本机还没补齐时先请用户再同步一次，没处理的改名到时还会提示
    val first = pending.firstOrNull().takeIf { result.messageKind != SyncResultMessage.LOCAL_CHANGES_PENDING }
        ?: return completedSyncText(result, webDav)
    return feedbackText(CoreCommonR.string.sync_playlist_rename_pending, pending.size, first.playlistName, first.remotePlaylistName)
}

private fun completedSyncText(result: SyncResult, webDav: Boolean): UiText = when (result.messageKind) {
    SyncResultMessage.MERGED -> feedbackText(if (webDav) CoreCommonR.string.webdav_sync_success_detail
        else CoreCommonR.string.github_sync_success_detail)
    SyncResultMessage.INITIAL_UPLOADED -> feedbackText(CoreCommonR.string.sync_initial_uploaded)
    SyncResultMessage.NO_CHANGE -> feedbackText(if (webDav) CoreCommonR.string.webdav_sync_no_change
        else CoreCommonR.string.github_sync_no_change)
    SyncResultMessage.LOCAL_CHANGES_PENDING -> feedbackText(CoreCommonR.string.sync_local_changes_pending)
    SyncResultMessage.CUSTOM -> UiText.Literal(result.message)
}

/** GitHub 和 WebDAV 手动同步共用的结果记录，异常堆栈由同步模块留下 */
internal fun logManualSyncResult(tag: String, result: Result<SyncResult>) {
    val error = result.exceptionOrNull()
    if (error != null) {
        NPLogger.w(tag, "Manual sync failed", error)
        return
    }
    val sync = result.getOrNull() ?: return
    val summary = "kind=${sync.messageKind}, playlists=+${sync.playlistsAdded}/~${sync.playlistsUpdated}/-${sync.playlistsDeleted}, " +
        "songs=+${sync.songsAdded}/-${sync.songsRemoved}, conflicts=${sync.conflicts.size}"
    if (sync.success) NPLogger.i(tag, "Manual sync finished: $summary")
    else NPLogger.w(tag, "Manual sync did not complete: $summary")
}

internal fun syncFailureText(error: Throwable?, @StringRes fallback: Int): UiText {
    if (error is GitHubRateLimitException) {
        val seconds = (error.retryAtMillis.coerceAtLeast(0L) - System.currentTimeMillis().coerceAtLeast(0L))
            .coerceAtLeast(0L) / 1_000L + 1L
        return UiText.Plural(
            CoreCommonR.plurals.github_rate_limit_message,
            seconds.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            listOf(seconds, feedbackText(
                if (error.automaticRetryAllowed) CoreCommonR.string.github_rate_limit_continue
                else CoreCommonR.string.github_rate_limit_paused
            ))
        )
    }
    if (error is SyncArchiveCapacityException) return feedbackText(CoreCommonR.string.sync_capacity_exceeded)
    return error?.message?.let { UiText.Literal(it) } ?: feedbackText(fallback)
}
