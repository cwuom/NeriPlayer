package moe.ouom.neriplayer.ui.screen.tab.explore

import android.content.Context
import android.content.res.Resources
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.launchLocalPlaylistMutation
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.download.neteaseLibraryCopies
import moe.ouom.neriplayer.ui.feedback.showNeriSnackbar
import moe.ouom.neriplayer.ui.util.copyPlainTextSafely
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope

/** 平台搜索结果与音乐服务器标签共用这三个动作，避免两份实现各自漂移 */
@Stable
internal class ExploreSongActionHandlers(
    private val context: Context,
    private val resources: Resources,
    private val clipboard: Clipboard,
    private val scope: CoroutineScope,
    private val repo: LocalPlaylistRepository,
    private val snackbarHostState: SnackbarHostState,
    private val localPlaylistsReady: Boolean
) {
    fun rowActions(
        song: SongItem,
        onClick: () -> Unit,
        onPlayNow: (SongItem) -> Unit,
        onPlayNext: (SongItem) -> Unit,
        onAddToQueueEnd: (SongItem) -> Unit
    ) = ExploreSongRowActions(
        onClick = onClick,
        onPlayNow = { onPlayNow(song) },
        onPlayNext = { onPlayNext(song) },
        onAddToQueueEnd = { onAddToQueueEnd(song) },
        onDownload = { download(song) },
        onToggleFavorite = { toggleFavorite(song) },
        onCopyInfo = { copyInfo(song) }
    )

    fun download(song: SongItem) {
        if (song in neteaseLibraryCopies().value) {
            scope.launch { snackbarHostState.showNeriSnackbar(resources.getString(AppR.string.local_songs_already_downloaded)) }
            return
        }
        GlobalDownloadManager.startDownload(context, song)
        scope.launch {
            snackbarHostState.showNeriSnackbar(
                resources.getString(CoreCommonR.string.download_starting, song.displayName())
            )
        }
    }

    fun toggleFavorite(song: SongItem) {
        if (!localPlaylistsReady) return
        scope.launchLocalPlaylistMutation("toggleFavoriteFromExplore") {
            // 以点击时的收藏夹为准，列表上的收藏标记可能还没刷新
            val isFavoriteAtAction = FavoritesPlaylist.firstOrNull(repo.playlists.value, context)
                ?.songs
                ?.any { FavoritesPlaylist.matchesSong(it, song) } == true
            if (isFavoriteAtAction) repo.removeFromFavorites(song) else repo.addToFavorites(song)
        }
    }

    fun tell(message: String) {
        scope.launch { snackbarHostState.showNeriSnackbar(message) }
    }

    fun copyInfo(song: SongItem) {
        scope.launch {
            val result = clipboard.copyPlainTextSafely(label = "text", text = buildExploreSongInfo(song))
            snackbarHostState.showNeriSnackbar(resources.getString(exploreClipboardMessageRes(result)))
        }
    }
}

@Composable
internal fun rememberExploreSongActionHandlers(
    repo: LocalPlaylistRepository,
    snackbarHostState: SnackbarHostState,
    localPlaylistsReady: Boolean
): ExploreSongActionHandlers {
    val context = LocalContext.current
    val resources = LocalResources.current
    val clipboard = LocalClipboard.current
    val scope = rememberStorageSafeScope()
    return remember(context, resources, clipboard, scope, repo, snackbarHostState, localPlaylistsReady) {
        ExploreSongActionHandlers(context, resources, clipboard, scope, repo, snackbarHostState, localPlaylistsReady)
    }
}
