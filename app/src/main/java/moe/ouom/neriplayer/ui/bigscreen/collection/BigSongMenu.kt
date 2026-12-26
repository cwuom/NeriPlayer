package moe.ouom.neriplayer.ui.bigscreen.collection

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.local.media.isLocalSong
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.launchLocalPlaylistMutation
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.ui.bigscreen.component.BigOptionRow
import moe.ouom.neriplayer.ui.bigscreen.mod.BigModMenuRows
import moe.ouom.neriplayer.ui.bigscreen.shell.BigEnvironment
import moe.ouom.neriplayer.ui.util.rememberStorageSafeScope
import moe.ouom.neriplayer.util.format.formatDurationSec

/** 长按一首歌弹出的操作 */
@Composable
internal fun ColumnScope.BigSongMenu(song: SongItem, screen: BigEnvironment) {
    val scope = rememberStorageSafeScope()
    val repo = remember(screen.context) { LocalPlaylistRepository.getInstance(screen.context) }
    val playlists by repo.playlists.collectAsStateWithLifecycle()
    val favorite = remember(playlists, song) { isBigFavorite(playlists, song, screen.context) }
    val local = remember(song) { LocalSongSupport.isLocalSong(song, screen.context) }
    fun finish(@StringRes message: Int) {
        screen.panels.close()
        screen.tell(screen.context.getString(message))
    }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BigOptionRow(stringResource(AppR.string.tv_play_now), icon = Icons.Rounded.PlayArrow, onClick = {
            screen.panels.close()
            screen.playSingle(song)
        })
        BigOptionRow(stringResource(AppR.string.tv_play_next), icon = Icons.AutoMirrored.Rounded.PlaylistPlay, onClick = {
            screen.playback.addSongToQueueNextFromSearch(song)
            finish(AppR.string.tv_added_next)
        })
        BigOptionRow(stringResource(AppR.string.tv_add_to_queue), icon = Icons.AutoMirrored.Rounded.QueueMusic, onClick = {
            screen.playback.addSongToQueueEndFromSearch(song)
            finish(AppR.string.tv_added_queue)
        })
        BigOptionRow(
            title = stringResource(if (favorite) CoreCommonR.string.favorite_remove else CoreCommonR.string.favorite_add),
            icon = if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            onClick = {
                scope.launchLocalPlaylistMutation("toggleFavoriteFromTv", onResult = { screen.tell(screen.context.getString(bigFavoriteMessage(it))) }) {
                    // 以按下时的收藏夹为准，面板上的状态可能还没刷新
                    val remove = isBigFavorite(repo.playlists.value, song, screen.context)
                    if (remove) repo.removeFromFavorites(song) else repo.addToFavorites(song)
                    !remove
                }
            }
        )
        BigAddToPlaylistRow(song, screen, screen.panels)
        if (!local) BigOptionRow(stringResource(CoreCommonR.string.download_to_local), icon = Icons.Rounded.Download, onClick = {
            GlobalDownloadManager.startDownload(screen.context, song)
            screen.panels.close()
            screen.tell(screen.context.getString(CoreCommonR.string.download_starting, song.displayName()))
        })
        BigModMenuRows(song, onPicked = screen.panels::close)
    }
}

/** [result] 里是收藏后的状态；没写进去就不能说已经收藏 */
@StringRes
internal fun bigFavoriteMessage(result: Result<Boolean>): Int = result.fold(
    onSuccess = { added -> if (added) CoreCommonR.string.favorite_added else CoreCommonR.string.favorite_removed },
    onFailure = { CoreCommonR.string.server_action_failed }
)

internal fun isBigFavorite(playlists: List<LocalPlaylist>, song: SongItem, context: Context): Boolean =
    FavoritesPlaylist.firstOrNull(playlists, context)?.songs?.any { FavoritesPlaylist.matchesSong(it, song) } == true

@Composable
internal fun ColumnScope.BigBiliPartsPanel(info: VideoBasicInfo, onPlay: (Int) -> Unit) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        itemsIndexed(info.pages, key = { _, page -> page.cid }) { index, page ->
            BigOptionRow(
                title = "P${page.page}  ${page.part.ifBlank { info.title }}",
                value = formatDurationSec(page.durationSec),
                onClick = { onPlay(index) }
            )
        }
    }
}
