package moe.ouom.neriplayer.core.download.favorite

import android.content.Context
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.FavoritesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.traffic.currentDownloadNetworkTypeOrNull

/** 开关打开期间，把新加入「我喜欢的音乐」的歌曲排进下载队列；已有的歌曲由设置页询问后再下载 */
class FavoriteAutoDownload internal constructor(
    private val scope: CoroutineScope,
    private val enabled: Flow<Boolean>,
    private val favorites: Flow<List<SongItem>>,
    private val pending: PendingFavoriteKeys,
    private val hasLocalCopy: (SongItem) -> Boolean,
    private val download: suspend (List<SongItem>) -> Boolean
) {
    constructor(
        context: Context,
        scope: CoroutineScope,
        enabled: Flow<Boolean>,
        repository: LocalPlaylistRepository,
        hasLocalCopy: (SongItem) -> Boolean
    ) : this(
        scope = scope,
        enabled = enabled,
        favorites = loadedFavoriteSongs(repository.initializationReadyFlow, repository.playlists),
        pending = StoredPendingFavoriteKeys(context.applicationContext),
        hasLocalCopy = hasLocalCopy,
        download = { songs -> AutomaticDownloadQueue.enqueue(context.applicationContext, songs) }
    )

    fun start() {
        scope.launch {
            enabled.distinctUntilChanged().collectLatest { on ->
                if (on) downloadAdditions() else pending.update { emptySet() }
            }
        }
    }

    private suspend fun downloadAdditions() {
        var known = favorites.first().stableKeys() - pending.read()
        favorites.collectLatest { songs ->
            val current = songs.stableKeys()
            known = known intersect current
            val added = songs.filterNot { it.stableKey() in known }
            val addedKeys = added.stableKeys()
            pending.update { keys -> (keys intersect current) + addedKeys }
            if (added.isEmpty()) return@collectLatest
            delay(ADDITION_DEBOUNCE)
            val missing = added.filterNot(hasLocalCopy)
            if (missing.isNotEmpty()) retryUntilQueued { download(missing) }
            known = current
            pending.update { keys -> keys - addedKeys }
        }
    }

    internal companion object {
        val ADDITION_DEBOUNCE = 1.seconds
        val RETRY_DELAY = 30.seconds
    }
}

/** 还没有下载、也不是本地文件的歌曲 */
fun List<SongItem>.notDownloaded(): List<SongItem> =
    filterNot { LocalSongSupport.isLocalSong(it) || GlobalDownloadManager.hasDownloadedSongCached(it) }

/** 有 WIFI 时按普通批次开始并显示整体进度，否则和自动下载一样排队等 WIFI */
fun downloadExistingFavorites(context: Context, songs: List<SongItem>) {
    val appContext = context.applicationContext
    if (appContext.currentDownloadNetworkTypeOrNull() == TrafficNetworkType.WIFI) {
        GlobalDownloadManager.startBatchDownload(appContext, songs, wifiOnly = true)
        return
    }
    GlobalDownloadManager.scope.launch {
        queueChosenFavorites(songs, StoredPendingFavoriteKeys(appContext)) { AutomaticDownloadQueue.enqueue(appContext, it) }
    }
}

/** 先记下再写入队列，中途退出应用时由下次启动的 [FavoriteAutoDownload] 继续 */
internal suspend fun queueChosenFavorites(
    songs: List<SongItem>,
    pending: PendingFavoriteKeys,
    enqueue: suspend (List<SongItem>) -> Boolean
) {
    val chosen = songs.stableKeys()
    pending.update { keys -> keys + chosen }
    retryUntilQueued { enqueue(songs) }
    pending.update { keys -> keys - chosen }
}

private suspend fun retryUntilQueued(enqueue: suspend () -> Boolean) {
    while (true) {
        val queued = try {
            enqueue()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            NPLogger.w("FavoriteAutoDownload", "喜欢的音乐写入下载队列失败，稍后重试", error)
            false
        }
        if (queued) return
        delay(FavoriteAutoDownload.RETRY_DELAY)
    }
}

// 歌单加载失败时先是空列表，重试成功才出现全部歌曲；没就绪就开始比较会把整个列表当成新加入的
@OptIn(ExperimentalCoroutinesApi::class)
internal fun loadedFavoriteSongs(
    ready: Flow<Boolean>,
    playlists: Flow<List<LocalPlaylist>>
): Flow<List<SongItem>> = ready.distinctUntilChanged()
    .flatMapLatest { loaded -> if (loaded) playlists else emptyFlow() }
    .map { FavoritesPlaylist.firstOrNull(it)?.songs.orEmpty() }
    .distinctUntilChanged()

private fun List<SongItem>.stableKeys(): Set<String> = mapTo(HashSet(size), SongItem::stableKey)
