package moe.ouom.neriplayer.ui.viewmodel.playlist

import android.content.Context
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.policy.toPlaybackSongItem
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.runLocalPlaylistMutationSafely
import moe.ouom.neriplayer.data.local.refresh.LocalLibraryRemover
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.data.model.download.DownloadedSongDeleteResult

/** 删除下载的歌曲，并清掉本地库里指向这些文件的条目 */
internal suspend fun deleteDownloadedSongsAndLibraryEntries(
    context: Context,
    songs: List<DownloadedSong>,
    deleteEntireLibrary: Boolean = false
): DownloadedSongDeleteResult {
    val result = GlobalDownloadManager.deleteDownloadedSongsWithResult(context, songs, deleteEntireLibrary)
    if (result.deletedSongs.isNotEmpty()) {
        runLocalPlaylistMutationSafely("removeEntriesOfDeletedDownloads") {
            LocalLibraryRemover(LocalPlaylistRepository.getInstance(context))
                .removeDeletedFiles(result.deletedSongs.map { it.toPlaybackSongItem() })
        }
    }
    return result
}
