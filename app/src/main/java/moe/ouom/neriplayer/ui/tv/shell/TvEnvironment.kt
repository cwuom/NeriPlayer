package moe.ouom.neriplayer.ui.tv.shell

import android.content.Context
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.platform.youtube.api.transport.stableYouTubeMusicId
import moe.ouom.neriplayer.ui.AppPlaybackActions
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.screen.host.HomeSelectedItem
import moe.ouom.neriplayer.ui.screen.host.recentSelectedItem
import moe.ouom.neriplayer.ui.tv.collection.TvBiliPartsPanel
import moe.ouom.neriplayer.ui.tv.collection.TvCollection
import moe.ouom.neriplayer.ui.tv.collection.TvSongMenu
import moe.ouom.neriplayer.ui.tv.component.TvPanelState
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem

/** 各页面共用的入口：打开歌单、播放、弹出面板 */
@Stable
internal class TvEnvironment(
    val context: Context,
    val scope: CoroutineScope,
    val navigator: TvNavigator,
    val panels: TvPanelState,
    val playback: AppPlaybackActions,
    val openPlayer: () -> Unit
) {
    var offlineMode by mutableStateOf(false)
    private var biliLookup: Job? = null

    fun open(collection: TvCollection) {
        recordTvOpen(collection)
        navigator.open(TvPage.Songs(collection))
    }

    fun openArtist(name: String) = navigator.open(TvPage.Songs(TvCollection.LocalArtist(name)))

    fun play(songs: List<SongItem>, index: Int, sourceRoute: String? = null) {
        if (index in songs.indices) playback.playSongsAndOpenNowPlaying(songs, index, sourceRoute)
    }

    fun playShuffled(songs: List<SongItem>, sourceRoute: String? = null) {
        if (songs.isEmpty()) return
        PlayerManager.setShuffle(true)
        play(songs, songs.indices.random(), sourceRoute)
    }

    /** B 站视频可能分好几段，先查一下再决定是直接播放还是让用户挑一段 */
    fun playBili(videos: List<BiliVideoItem>, index: Int, sourceRoute: String? = null) {
        val video = videos.getOrNull(index) ?: return
        if (offlineMode) return playback.playBiliAudioAndOpenNowPlayingWithSource(videos, index, sourceRoute)
        biliLookup?.cancel()
        biliLookup = scope.launch {
            val info = biliVideoInfo(video)
            if (info != null && info.pages.size > 1) {
                showBiliParts(info, video.coverUrl, sourceRoute)
            } else {
                playback.playBiliAudioAndOpenNowPlayingWithSource(videos, index, sourceRoute)
            }
        }
    }

    /** 搜到的视频只有编号；不分段时按 [playWhole] 播放整个列表 */
    fun playBiliSong(song: SongItem, playWhole: () -> Unit) {
        if (offlineMode) return playWhole()
        biliLookup?.cancel()
        biliLookup = scope.launch {
            val info = biliVideoInfo(BiliVideoItem(song.id, "", song.name, song.artist, 0L, song.coverUrl.orEmpty(), 0))
            if (info != null && info.pages.size > 1) showBiliParts(info, song.coverUrl.orEmpty(), sourceRoute = null) else playWhole()
        }
    }

    /** 查不到分段信息时仍然按单段播放，播放器自己会给出失败原因 */
    private suspend fun biliVideoInfo(video: BiliVideoItem): VideoBasicInfo? = withContext(Dispatchers.IO) {
        try {
            if (video.bvid.isNotBlank()) AppContainer.biliClient.getVideoBasicInfoByBvid(video.bvid)
            else AppContainer.biliClient.getVideoBasicInfoByAvid(video.id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            NPLogger.w(TAG, "Bilibili parts unavailable: aid=${video.id}", error)
            null
        }
    }

    private fun showBiliParts(info: VideoBasicInfo, coverUrl: String, sourceRoute: String?) =
        panels.show(title = context.getString(AppR.string.tv_bili_parts), subtitle = info.title) {
            TvBiliPartsPanel(info) { part ->
                panels.close()
                playback.playBiliPartsAndOpenNowPlayingWithSource(info, part, coverUrl.ifBlank { info.coverUrl }, sourceRoute)
            }
        }

    fun showSongMenu(song: SongItem) = panels.show(song.displayName(), song.displayArtist()) { TvSongMenu(song, this@TvEnvironment) }

    fun tell(message: String) = AppFeedback.showToast(context, message)

    private companion object {
        const val TAG = "TvEnvironment"
    }
}

internal val LocalTv = staticCompositionLocalOf<TvEnvironment> { error("TV environment has not been provided") }

/** 和手机界面共用同一份“继续播放”记录 */
private fun recordTvOpen(collection: TvCollection) {
    val entry = tvUsageEntry(collection) ?: return
    AppContainer.launchBackgroundIo {
        AppContainer.playlistUsageRepo.recordOpen(
            id = entry.id,
            name = entry.name,
            picUrl = entry.picUrl,
            trackCount = entry.trackCount,
            source = entry.source,
            fid = entry.fid ?: 0L,
            mid = entry.mid ?: 0L,
            browseId = entry.browseId,
            playlistId = entry.playlistId,
            subtype = entry.subtype,
            subtitle = entry.subtitle
        )
    }
}

/** 手机界面的“继续播放”认得的才记，歌手、音乐服务器和模组的内容不记 */
internal fun tvUsageEntry(collection: TvCollection): UsageEntry? = when (collection) {
    is TvCollection.Netease -> with(collection.playlist) { usage(id, name, picUrl, trackCount, "netease") }
    is TvCollection.NeteaseAlbum -> with(collection.album) { usage(id, name, picUrl, size, "neteaseAlbum") }
    is TvCollection.Bili -> with(collection.playlist) {
        usage(mediaId, title, coverUrl, count, "bili").copy(fid = fid, mid = mid, subtype = kind.name, subtitle = subtitle)
    }
    is TvCollection.YouTube -> with(collection.playlist) {
        usage(stableYouTubeMusicId(playlistId.ifBlank { browseId }), title, coverUrl, trackCount, "youtubeMusic")
            .copy(browseId = browseId, playlistId = playlistId)
    }
    is TvCollection.Local -> usage(collection.playlistId, collection.title, collection.coverUrl, collection.songCount, PlaylistUsageRepository.SOURCE_LOCAL)
    else -> null
}

private fun usage(id: Long, name: String, cover: String?, tracks: Int, source: String) =
    UsageEntry(id = id, name = name, picUrl = cover, trackCount = tracks, source = source, lastOpened = 0L, openCount = 0)

/** “继续播放”里的一项对应的歌单；来自更新版本、这里不认识的来源返回空 */
internal fun tvCollectionOf(entry: UsageEntry, context: Context?): TvCollection? = when (val item = recentSelectedItem(entry, context)) {
    is HomeSelectedItem.Netease -> TvCollection.Netease(item.playlist)
    is HomeSelectedItem.NeteaseAlbumList -> TvCollection.NeteaseAlbum(item.album)
    is HomeSelectedItem.Local -> TvCollection.Local(item.playlistId, entry.name, entry.picUrl, entry.trackCount)
    is HomeSelectedItem.LocalArtist -> TvCollection.LocalArtist(item.artistName)
    is HomeSelectedItem.Bili -> TvCollection.Bili(item.playlist)
    is HomeSelectedItem.YouTubeMusic -> TvCollection.YouTube(item.playlist)
    else -> null
}
