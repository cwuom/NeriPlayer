package moe.ouom.neriplayer.ui.component.download

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.local.playlist.NeteaseLibraryCopies
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.feedback.AppFeedback

/**
 * 界面上是否显示为已下载：下载目录里有，或者从文件夹导入的文件就是这首网易云歌曲
 *
 * 只用于显示和下载入口；读歌词、封面时要的是下载目录里的附属文件，仍然只看 [GlobalDownloadManager]
 */
@Composable
internal fun rememberSongDownloaded(song: SongItem, downloadPresenceVersion: Int): Boolean {
    val managed = remember(song, downloadPresenceVersion) { GlobalDownloadManager.hasDownloadedSongCached(song) }
    val copies by neteaseLibraryCopies().collectAsStateWithLifecycle()
    return managed || remember(song, copies) { song in copies }
}

/** 已经导入过的歌曲不再下载一份；一首都不用下载时提示一句并返回 false */
internal fun startMissingSongDownloads(
    context: Context,
    songs: List<SongItem>,
    onStarted: () -> Unit = {},
    copies: NeteaseLibraryCopies = neteaseLibraryCopies().value,
    download: (Context, List<SongItem>, onStarted: () -> Unit) -> Unit = GlobalDownloadManager::startBatchDownload
): Boolean {
    val missing = songs.filterNot(copies::contains)
    if (missing.isNotEmpty()) {
        download(context, missing, onStarted)
    } else if (songs.isNotEmpty()) {
        AppFeedback.show(context, context.getString(AppR.string.local_songs_already_downloaded))
    }
    return missing.isNotEmpty()
}

private val noLibraryCopies = MutableStateFlow(NeteaseLibraryCopies.EMPTY)

internal fun neteaseLibraryCopies(): StateFlow<NeteaseLibraryCopies> =
    if (AppContainer.isInitialized()) AppContainer.neteaseLibraryCopies else noLibraryCopies
