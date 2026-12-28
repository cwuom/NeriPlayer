package moe.ouom.neriplayer.ui.component.playlist.selection

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.runLocalPlaylistMutationSafely
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.download.BatchDownloadManagerSheet
import moe.ouom.neriplayer.ui.component.local.LocalSongSyncConfirmDialog
import moe.ouom.neriplayer.ui.component.playlist.PlaylistExportSheet
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.screen.playlist.FavoriteSongLookup
import moe.ouom.neriplayer.ui.screen.playlist.detail.launchExportToLocalPlaylist
import moe.ouom.neriplayer.ui.screen.playlist.detail.launchExportToNewLocalPlaylist

/** 除了放进播放队列，这一页还能对选中的歌做什么 */
@Immutable
internal class SelectionTools(
    /**
     * 页面自己的选歌单面板，不传时用通用的。收到的是点下去那一刻选中的歌，
     * 面板开着时列表可能刷新，要一直用这一份
     */
    val onAddToPlaylist: ((List<SongItem>) -> Unit)? = null,
    /** 收到的歌里没有本地文件。不传时直接下载并打开下载进度 */
    val onDownload: ((List<SongItem>) -> Unit)? = null,
    /** 这一页全是本地文件时为 false。否则选中的歌里有能下载的才显示下载 */
    val canDownload: Boolean = true,
    /** 这一页就是我喜欢的音乐时不用再收藏一遍 */
    val canFavorite: Boolean = true,
    val removal: SelectionRemoval? = null,
    /** 页面正在改歌单，做完之前不能下载和移除 */
    val busy: Boolean = false
)

/** 把选中的歌从这一页拿掉。有的页面只是移出歌单，有的会删除文件，确认由页面自己来问 */
@Immutable
internal class SelectionRemoval(
    @param:StringRes val label: Int = CoreCommonR.string.common_delete_selected,
    val icon: ImageVector = Icons.Rounded.DeleteOutline,
    val enabled: Boolean = true,
    val onRemove: () -> Unit
)

/** 托盘自己打开的面板和对话框，页面不用各写一份 */
@Stable
internal class SelectionToolSheets {
    var choosingPlaylist by mutableStateOf<List<SongItem>?>(null)
    var confirmingFavorite by mutableStateOf<List<SongItem>?>(null)
    var showingDownloads by mutableStateOf(false)

    /** [scope] 要活得比面板久，选好歌单面板就关了，写入和提示还没做完 */
    @Composable
    fun Show(
        scope: CoroutineScope,
        onPickFavorites: (List<SongItem>) -> Unit,
        onFavorite: (List<SongItem>) -> Unit,
        onDone: () -> Unit
    ) {
        choosingPlaylist?.let { songs ->
            SelectionPlaylistSheet(songs, scope, onDismiss = { choosingPlaylist = null }, onDone, onFavorite = { onPickFavorites(songs) })
        }
        confirmingFavorite?.let { songs ->
            LocalSongSyncConfirmDialog(
                actionLabel = stringResource(CoreCommonR.string.favorite_add),
                onConfirm = {
                    confirmingFavorite = null
                    onFavorite(songs)
                    onDone()
                },
                onDismiss = { confirmingFavorite = null }
            )
        }
        if (showingDownloads) {
            val tasks by GlobalDownloadManager.downloadTasks.collectAsStateWithLifecycle()
            BatchDownloadManagerSheet(tasks, onDismiss = { showingDownloads = false })
        }
    }
}

/**
 * 把 [songs] 加进一个歌单。选中的是我喜欢的音乐时交给 [onFavorite]，与点托盘上的爱心一样，
 * 该提醒不能同步的会提醒，撤销时也只拿掉新收藏的
 */
@Composable
internal fun SelectionPlaylistSheet(
    songs: List<SongItem>, scope: CoroutineScope, onDismiss: () -> Unit, onDone: () -> Unit, onFavorite: () -> Unit
) {
    val context = LocalContext.current
    val repository = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val playlists by repository.playlists.collectAsStateWithLifecycle()
    PlaylistExportSheet(
        title = stringResource(CoreCommonR.string.playlist_add_to),
        playlists = playlists.filterNot { LocalFilesPlaylist.isSystemPlaylist(it, context) },
        selectedCount = songs.size,
        createActionLabel = stringResource(CoreCommonR.string.playlist_create_and_add),
        onDismissRequest = onDismiss,
        onCreateAndExport = { name ->
            scope.launchExportToNewLocalPlaylist("createPlaylistFromSelection", context, null, repository, name, songs)
            onDone()
        },
        onExportToPlaylist = { playlist ->
            if (FavoritesPlaylist.isSystemPlaylist(playlist, context)) {
                onFavorite()
            } else {
                scope.launchExportToLocalPlaylist("addSelectionToPlaylist", context, null, repository, playlist, songs)
                onDone()
            }
        }
    )
}

/** 一次收藏选中的歌，提示里可以撤销。分 P 面板点完就关上，写入不能跟着面板一起取消 */
internal fun favoriteSelectedSongs(context: Context, songs: List<SongItem>) {
    AppContainer.launchBackgroundIo { favoriteSongs(context, LocalPlaylistRepository.getInstance(context), songs) }
}

internal suspend fun favoriteSongs(context: Context, repository: LocalPlaylistRepository, songs: List<SongItem>) {
    runLocalPlaylistMutationSafely("favoriteSelectedSongs") { addMissingFavorites(context, repository, songs) }
        .onSuccess { added -> showFavorited(context, repository, added) }
        .onFailure { AppFeedback.show(context, context.getString(CoreCommonR.string.server_action_failed)) }
}

/** 返回新收藏的歌，已经收藏过的不再加一遍 */
private suspend fun addMissingFavorites(context: Context, repository: LocalPlaylistRepository, songs: List<SongItem>): List<SongItem> {
    check(repository.awaitInitialized()) { "playlists could not be read" }
    val favorites = checkNotNull(FavoritesPlaylist.firstOrNull(repository.playlists.value, context)) { "favorites are missing" }
    val saved = FavoriteSongLookup(favorites.songs)
    return repository.addSongsToPlaylistWithResult(favorites.id, songs.filterNot(saved::contains)).addedSongs
}

private fun showFavorited(context: Context, repository: LocalPlaylistRepository, added: List<SongItem>) {
    if (added.isEmpty()) {
        AppFeedback.show(context, context.getString(R.string.selection_favorite_already))
        return
    }
    AppFeedback.showWithAction(
        context = context,
        message = context.resources.getQuantityString(R.plurals.selection_favorite_done, added.size, added.size),
        actionLabel = context.getString(CoreCommonR.string.playlist_batch_export_undo)
    ) {
        val undone = runLocalPlaylistMutationSafely("undoFavoriteSelectedSongs") {
            FavoritesPlaylist.firstOrNull(repository.playlists.value, context)
                ?.let { repository.removeSongsFromPlaylistByIdentity(it.id, added) }
        }
        val message = if (undone.isSuccess) CoreCommonR.string.favorite_removed else CoreCommonR.string.server_action_failed
        AppFeedback.show(context, context.getString(message))
    }
}
