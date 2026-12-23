package moe.ouom.neriplayer.core.mod.data

import android.content.Context
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.manager.runtime.startBatchDownloadCounted
import moe.ouom.neriplayer.data.identity.resolvedLocalFileName
import moe.ouom.neriplayer.data.identity.toPlaybackSongItem
import moe.ouom.neriplayer.data.identity.toSyncableRemoteSongOrNull
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedSong
import moe.ouom.neriplayer.mod.broker.data.ModDownload
import moe.ouom.neriplayer.mod.broker.data.ModDownloadPage
import moe.ouom.neriplayer.mod.broker.data.ModDownloads
import moe.ouom.neriplayer.ui.viewmodel.playlist.deleteDownloadedSongsAndLibraryEntries

/** 下载管理里的那份名单，本来就在内存里，这里不另外存。下载和删除都走用户平时用的入口 */
internal class AppModDownloads(private val context: Context) : ModDownloads {
    override suspend fun list(query: String, after: Int, limit: Int): ModDownloadPage {
        awaitCatalog()
        return withContext(Dispatchers.IO) {
            pageOfDownloads(GlobalDownloadManager.downloadedSongs.value, query, after, limit) { it.asOriginalSong(context) }
        }
    }

    override suspend fun has(songs: List<SongItem>): List<Boolean> {
        awaitCatalog()
        return songs.map(GlobalDownloadManager::hasDownloadedSongCached)
    }

    override suspend fun start(songs: List<SongItem>): Int = startBatchDownloadCounted(context, songs)

    override suspend fun delete(songs: List<SongItem>): Int {
        awaitCatalog()
        val files = songs.mapNotNull(GlobalDownloadManager::findDownloadedSongCached).distinctBy(DownloadedSong::deletionIdentity)
        if (files.isEmpty()) return 0
        // 用户已经同意了，删到一半时模组被停用也要删完，不然名单和文件对不上
        val result = withContext(NonCancellable) { deleteDownloadedSongsAndLibraryEntries(context, files) }
        if (result.deletedSongs.isEmpty()) throw IOException("the files could not be deleted")
        return result.deletedSongs.size
    }

    private suspend fun awaitCatalog() {
        withTimeoutOrNull(CATALOG_TIMEOUT_MILLIS) { GlobalDownloadManager.downloadedSongCatalogReady.first { it } }
            ?: throw IOException("the downloaded songs are still being read, try again later")
    }

    private companion object {
        const val CATALOG_TIMEOUT_MILLIS = 20_000L
    }
}

internal fun pageOfDownloads(
    downloads: List<DownloadedSong>, query: String, after: Int, limit: Int, song: (DownloadedSong) -> SongItem
): ModDownloadPage {
    val words = query.trim()
    val found = if (words.isEmpty()) downloads else downloads.filter { download ->
        listOf(download.displayName(), download.displayArtist(), download.album).any { it.contains(words, ignoreCase = true) }
    }
    val items = found.sortedByDescending(DownloadedSong::downloadTime).drop(after).take(limit).map {
        ModDownload(song(it), it.fileSize, it.format(), it.downloadTime)
    }
    return ModDownloadPage(items, found.size, found.sumOf(DownloadedSong::fileSize))
}

/** 按原来的平台交给模组，编号才能用在别处。播放时应用自己会用下载好的文件 */
private fun DownloadedSong.asOriginalSong(context: Context): SongItem =
    toPlaybackSongItem().let { it.toSyncableRemoteSongOrNull(context) ?: it }

private fun DownloadedSong.format(): String =
    resolvedLocalFileName().orEmpty().substringAfterLast('.', "").lowercase(Locale.ROOT).takeIf(FILE_FORMAT::matches).orEmpty()

private val FILE_FORMAT = Regex("[a-z0-9]{1,5}")
