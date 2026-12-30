package moe.ouom.neriplayer.ui.screen.playlist.sourcesync

import android.content.res.Resources
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSourceSyncResult
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceStatus
import moe.ouom.neriplayer.data.model.playlist.sync.PlaylistSyncSourceType

internal fun PlaylistSyncSourceType.labelRes(): Int = when (this) {
    PlaylistSyncSourceType.NETEASE_PLAYLIST -> AppR.string.playlist_source_sync_platform_netease
    PlaylistSyncSourceType.BILIBILI_FAVORITE_FOLDER -> AppR.string.playlist_source_sync_platform_bilibili
}

internal fun PlaylistSyncSourceStatus.labelRes(): Int = when (this) {
    PlaylistSyncSourceStatus.IDLE -> AppR.string.playlist_source_sync_status_idle
    PlaylistSyncSourceStatus.SUCCESS -> AppR.string.playlist_source_sync_status_success
    PlaylistSyncSourceStatus.AUTH_REQUIRED -> AppR.string.playlist_source_sync_status_auth_required
    PlaylistSyncSourceStatus.INCOMPLETE -> AppR.string.playlist_source_sync_status_incomplete
    PlaylistSyncSourceStatus.NOT_FOUND -> AppR.string.playlist_source_sync_status_not_found
    PlaylistSyncSourceStatus.NETWORK_ERROR -> AppR.string.playlist_source_sync_status_network_error
    PlaylistSyncSourceStatus.FAILED -> AppR.string.playlist_source_sync_status_failed
}

internal fun PlaylistSyncSourceStatus.isError(): Boolean =
    this != PlaylistSyncSourceStatus.IDLE && this != PlaylistSyncSourceStatus.SUCCESS

internal fun formatPlaylistSourceSyncResult(
    resources: Resources,
    result: PlaylistSourceSyncResult
): String = when {
    result.skippedBecauseOffline -> resources.getString(AppR.string.playlist_source_sync_offline_notice)
    result.skippedBecauseBusy -> resources.getString(AppR.string.playlist_source_sync_in_progress)
    result.playlistUnavailable -> resources.getString(CoreCommonR.string.local_playlist_initialization_failed)
    result.hasFailures && result.addedCount == 0 && result.removedCount == 0 ->
        resources.getString(AppR.string.playlist_source_sync_result_failed, result.failedOutcomes.size)
    result.hasFailures -> resources.getString(
        AppR.string.playlist_source_sync_result_partial,
        result.addedCount,
        result.removedCount,
        result.failedOutcomes.size
    )
    result.addedCount == 0 && result.removedCount == 0 ->
        resources.getString(AppR.string.playlist_source_sync_result_up_to_date)
    else -> resources.getString(
        AppR.string.playlist_source_sync_result_updated,
        result.addedCount,
        result.removedCount
    )
}
