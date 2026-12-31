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
import moe.ouom.neriplayer.data.identity.identity
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.runLocalPlaylistMutationSafely
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.download.BatchDownloadManagerSheet
import moe.ouom.neriplayer.ui.component.local.LocalSongSyncConfirmDialog
import moe.ouom.neriplayer.ui.component.playlist.PlaylistExportSheet
import moe.ouom.neriplayer.ui.component.playlist.prepare.SongPrepareSheet
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.screen.playlist.FavoriteSongLookup
import moe.ouom.neriplayer.ui.screen.playlist.detail.launchExportToLocalPlaylist
import moe.ouom.neriplayer.ui.screen.playlist.detail.launchExportToNewLocalPlaylist

/** 除了放进播放队列，这一页还能对选中的歌做什么 */
@Immutable
internal class SelectionTools(
    /** 页面自己的选歌单面板，不传时用通用的 */
    val onAddToPlaylist: ((SongsToAdd) -> Unit)? = null,
    /** 收到的歌里没有本地文件，真的开始下载以后要调用 onStarted。不传时直接下载并打开下载进度 */
    val onDownload: ((List<SongItem>, onStarted: () -> Unit) -> Unit)? = null,
    /** 这一页全是本地文件时为 false。否则选中的歌里有能下载的才显示下载 */
    val canDownload: Boolean = true,
    /** 这一页就是我喜欢的音乐时不用再收藏一遍 */
    val canFavorite: Boolean = true,
    /** 移到歌单里的某个位置，排好的顺序不能改时不传 */
    val onMove: SelectionAction? = null,
    /** 同步到网易云的歌单 */
    val onSync: SelectionAction? = null,
    val removal: SelectionRemoval? = null,
    /** 页面正在改歌单，做完之前不能下载和移除 */
    val busy: Boolean = false
)

/**
 * 交给选歌单面板的一批歌。从托盘来的是点下去那一刻选中的，面板开着时列表可能刷新，要一直用这一份
 *
 * 真的加进去以后才调用 [onAdded]，托盘在那里退出多选。没有写成或取消时不调用，选中的歌还留着
 */
@Immutable
internal class SongsToAdd(val songs: List<SongItem>, val onAdded: () -> Unit = {})

/** 由页面自己的面板或对话框接着办的事，什么时候退出多选也由页面决定 */
@Immutable
internal class SelectionAction(val enabled: Boolean = true, val onClick: () -> Unit)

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
    var choosingPlaylist by mutableStateOf<SongsToAdd?>(null)
    var confirmingFavorite by mutableStateOf<List<SongItem>?>(null)
    var showingDownloads by mutableStateOf(false)
    var preparing by mutableStateOf<SongsToAdd?>(null)

    /** [scope] 要活得比面板久，选好歌单面板就关了，写入和提示还没做完 */
    @Composable
    fun Show(scope: CoroutineScope, onPickFavorites: (List<SongItem>) -> Unit, onFavorite: (List<SongItem>) -> Unit) {
        choosingPlaylist?.let { request ->
            SelectionPlaylistSheet(
                request, scope, onDismiss = { choosingPlaylist = null }, onFavorite = { onPickFavorites(request.songs) }
            )
        }
        confirmingFavorite?.let { songs ->
            LocalSongSyncConfirmDialog(
                actionLabel = stringResource(CoreCommonR.string.favorite_add),
                onConfirm = {
                    confirmingFavorite = null
                    onFavorite(songs)
                },
                onDismiss = { confirmingFavorite = null }
            )
        }
        preparing?.let { SongPrepareSheet(it.songs, onStarted = it.onAdded, onDismissRequest = { preparing = null }) }
        if (showingDownloads) {
            val tasks by GlobalDownloadManager.downloadTasks.collectAsStateWithLifecycle()
            BatchDownloadManagerSheet(tasks, onDismiss = { showingDownloads = false })
        }
    }
}

/**
 * 把一批歌加进一个歌单。选中的是我喜欢的音乐时交给 [onFavorite]，与点托盘上的爱心一样，
 * 该提醒不能同步的会提醒，撤销时也只拿掉新收藏的
 */
@Composable
private fun SelectionPlaylistSheet(request: SongsToAdd, scope: CoroutineScope, onDismiss: () -> Unit, onFavorite: () -> Unit) {
    val context = LocalContext.current
    val repository = remember(context) { LocalPlaylistRepository.getInstance(context) }
    val playlists by repository.playlists.collectAsStateWithLifecycle()
    PlaylistExportSheet(
        title = stringResource(CoreCommonR.string.playlist_add_to),
        playlists = playlists.filterNot { LocalFilesPlaylist.isSystemPlaylist(it, context) },
        selectedCount = request.songs.size,
        createActionLabel = stringResource(CoreCommonR.string.playlist_create_and_add),
        onDismissRequest = onDismiss,
        onCreateAndExport = { name ->
            scope.launchExportToNewLocalPlaylist(
                "createPlaylistFromSelection", context, null, repository, name, request.songs, request.onAdded
            )
        },
        onExportToPlaylist = { playlist ->
            if (FavoritesPlaylist.isSystemPlaylist(playlist, context)) {
                onFavorite()
            } else {
                scope.launchExportToLocalPlaylist(
                    "addSelectionToPlaylist", context, null, repository, playlist, request.songs, request.onAdded
                )
            }
        }
    )
}

/** 一次收藏选中的歌，提示里可以撤销。写完以前页面可能已经关掉，写入不能跟着取消。[onResult] 说有没有写成，不在主线程上 */
internal fun favoriteSelectedSongs(context: Context, songs: List<SongItem>, onResult: (Boolean) -> Unit) {
    AppContainer.launchBackgroundIo { onResult(favoriteSongs(context, LocalPlaylistRepository.getInstance(context), songs)) }
}

/** 返回有没有写成，本来就全都收藏过了也算 */
internal suspend fun favoriteSongs(context: Context, repository: LocalPlaylistRepository, songs: List<SongItem>): Boolean =
    runLocalPlaylistMutationSafely("favoriteSelectedSongs") { addMissingFavorites(context, repository, songs) }
        .onSuccess { added -> showFavorited(context, repository, added) }
        // 没有写成时托盘和分 P 面板都还开着，应用的提示条会被面板挡住
        .onFailure { AppFeedback.show(context, context.getString(CoreCommonR.string.server_action_failed), preferSnackbar = false) }
        .isSuccess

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
    val count = favoriteCount(added)
    AppFeedback.showWithAction(
        context = context,
        message = context.resources.getQuantityString(R.plurals.selection_favorite_done, count, count),
        actionLabel = context.getString(CoreCommonR.string.playlist_batch_export_undo)
    ) {
        val undone = runLocalPlaylistMutationSafely("undoFavoriteSelectedSongs") { removeAddedFavorites(context, repository, added) }
        val message = if (undone.isSuccess) CoreCommonR.string.favorite_removed else CoreCommonR.string.server_action_failed
        if (undone.getOrDefault(true)) AppFeedback.show(context, context.getString(message))
    }
}

/** 收藏里同一首网易云歌曲只留一条，对应到它的几个本地文件一起收藏也只算一首 */
private fun favoriteCount(added: List<SongItem>): Int =
    added.distinctBy { FavoritesPlaylist.neteaseFavoriteSongId(it) ?: it.identity() }.size

/**
 * 只拿掉那一次收藏进去的，返回有没有拿掉。提示还在时用户可能取消后又收藏了同一首，别的设备也可能收藏过同一首，
 * 那是另一次收藏，要留着
 */
private suspend fun removeAddedFavorites(context: Context, repository: LocalPlaylistRepository, added: List<SongItem>): Boolean {
    val favorites = FavoritesPlaylist.firstOrNull(repository.playlists.value, context) ?: return false
    return repository.undoAddedSongs(favorites.id, added)
}
