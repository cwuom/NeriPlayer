package moe.ouom.neriplayer.core.di

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import moe.ouom.neriplayer.core.download.policy.toPlaybackSongItem
import moe.ouom.neriplayer.data.local.playlist.NeteaseLibraryCopies
import moe.ouom.neriplayer.data.local.playlist.mergeDownloadedSongs
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadedSong

/**
 * 把下载目录和导入的网易云歌曲合成一份列表，给媒体库、首页和详情页共用
 *
 * 批量下载时目录会连续变化，没有页面在看就不重算；初始值当场算好，页面打开时不会先闪一下空列表
 */
internal fun observeDownloadedLibrarySongs(
    downloads: StateFlow<List<DownloadedSong>>,
    copies: StateFlow<NeteaseLibraryCopies>,
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher = Dispatchers.Default
): StateFlow<List<SongItem>> = combine(downloads, copies, ::mergeDownloadedLibrary)
    .flowOn(dispatcher)
    .stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(stopTimeoutMillis = IDLE_STOP_MS),
        initialValue = mergeDownloadedLibrary(downloads.value, copies.value)
    )

private fun mergeDownloadedLibrary(downloads: List<DownloadedSong>, copies: NeteaseLibraryCopies): List<SongItem> =
    mergeDownloadedSongs(downloads.map { it.toPlaybackSongItem() }, copies.imported)

/**
 * [songs] 是 [observeDownloadedLibrarySongs] 给出的列表；下载目录还没读完，
 * 或者列表还没跟上刚读到的 [downloads] 时返回 null，这时的数量不能当真
 */
internal fun downloadedLibraryTrackCount(songs: List<SongItem>, catalogReady: Boolean, downloads: List<DownloadedSong>): Int? =
    songs.size.takeIf { catalogReady && it >= downloads.size }

private const val IDLE_STOP_MS = 5_000L

private val noDownloadedSongs = MutableStateFlow(emptyList<SongItem>())

/** 预览和界面测试里没有初始化 [AppContainer]，当作一首都没有 */
internal fun downloadedLibrarySongsOrEmpty(): StateFlow<List<SongItem>> =
    if (AppContainer.isInitialized()) AppContainer.downloadedLibrarySongs else noDownloadedSongs
