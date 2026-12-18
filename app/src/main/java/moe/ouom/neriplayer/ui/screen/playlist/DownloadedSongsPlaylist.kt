package moe.ouom.neriplayer.ui.screen.playlist

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.downloadedLibrarySongsOrEmpty
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist

/**
 * 界面上要显示的歌单内容
 *
 * 本地文件这个系统歌单存着所有导入的文件，它们在「文件夹」里浏览；
 * 歌单列表和详情页只拿它显示「已下载的歌曲」，存储里的内容不动
 */
@Composable
internal fun rememberDisplayedLocalPlaylist(playlist: LocalPlaylist?): LocalPlaylist? {
    if (playlist == null || !LocalFilesPlaylist.isSystemPlaylist(playlist, LocalContext.current)) return playlist
    val downloadedSongs by downloadedLibrarySongsOrEmpty().collectAsStateWithLifecycle()
    return remember(playlist, downloadedSongs) { playlist.showingSongs(downloadedSongs) }
}

@Composable
internal fun rememberDisplayedLocalPlaylists(playlists: List<LocalPlaylist>): List<LocalPlaylist> {
    val stored = playlists.firstOrNull { LocalFilesPlaylist.isSystemPlaylist(it, LocalContext.current) }
    val displayed = rememberDisplayedLocalPlaylist(stored)
    return remember(playlists, displayed) {
        if (stored == null || displayed == null) playlists else playlists.map { if (it === stored) displayed else it }
    }
}

internal fun LocalPlaylist.showingSongs(songs: List<SongItem>): LocalPlaylist = copy(songs = songs.toMutableList())

/** 只选了导入的歌曲时不说“删除”，免得让人以为文件会没 */
@Composable
internal fun deleteDownloadedSongsTitle(onlyLeavesLibrary: Boolean): String = stringResource(
    if (onlyLeavesLibrary) AppR.string.local_library_remove else CoreCommonR.string.local_files_delete_downloaded_title
)

/** 下载的歌曲连文件一起删，导入的只移出本地库；两种都选了就分开说清楚 */
@Composable
internal fun deleteDownloadedSongsMessage(downloadedCount: Int, importedCount: Int): String {
    if (downloadedCount == 0) {
        return pluralStringResource(AppR.plurals.local_library_remove_confirm, importedCount, importedCount)
    }
    val sentences = buildList {
        add(pluralStringResource(CoreCommonR.plurals.local_files_delete_downloaded_confirm, downloadedCount, downloadedCount))
        if (importedCount > 0) {
            add(pluralStringResource(AppR.plurals.local_files_remove_imported_confirm, importedCount, importedCount))
        }
    }
    return sentences.joinToString("\n\n")
}
