package moe.ouom.neriplayer.ui.bigscreen.shell

import android.content.Context
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.heartbeat.playAllStartIndex
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.platform.youtube.api.transport.stableYouTubeMusicId
import moe.ouom.neriplayer.ui.AppPlaybackActions
import moe.ouom.neriplayer.ui.bigscreen.collection.BigBiliPartsPanel
import moe.ouom.neriplayer.ui.bigscreen.collection.BigCollection
import moe.ouom.neriplayer.ui.bigscreen.collection.BigSongMenu
import moe.ouom.neriplayer.ui.bigscreen.component.BigPanelState
import moe.ouom.neriplayer.ui.feedback.AppFeedback
import moe.ouom.neriplayer.ui.screen.host.HomeSelectedItem
import moe.ouom.neriplayer.ui.screen.host.recentSelectedItem
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem

/** 各页面共用的入口：打开歌单、播放、弹出面板 */
@Stable
internal class BigEnvironment(
    val context: Context,
    val scope: CoroutineScope,
    val navigator: BigNavigator,
    val panels: BigPanelState,
    val playback: AppPlaybackActions,
    val openPlayer: () -> Unit
) {
    var offlineMode by mutableStateOf(false)
    private val partLookup = BigPartLookup(scope)

    /** 每次要放新的东西都会变。歌单和语音要先取一会儿，取完发现它变了，就是用户后来又点了别的 */
    var playRequest by mutableIntStateOf(0)
        private set

    fun open(collection: BigCollection) {
        recordBigOpen(collection)
        navigator.open(BigPage.Songs(collection))
    }

    fun openArtist(name: String) = navigator.open(BigPage.Songs(BigCollection.LocalArtist(name)))

    /** 用户点了要放的：前一个还没查完分段的视频就不再播放，也不再弹面板 */
    fun requestPlay(): Int {
        partLookup.cancel()
        return ++playRequest
    }

    /** 播放都从这里走 */
    private fun playNow(start: AppPlaybackActions.() -> Unit) {
        requestPlay()
        playback.start()
    }

    fun play(songs: List<SongItem>, index: Int, sourceRoute: String? = null) {
        if (index in songs.indices) playNow { playSongsAndOpenNowPlaying(songs, index, sourceRoute) }
    }

    /** 只插播这一首，队列不变 */
    fun playSingle(song: SongItem) = playNow { playSongPreservingQueueAndOpenNowPlaying(song) }

    /** 不问分段，从 [index] 开始放整个列表 */
    fun playVideos(videos: List<BiliVideoItem>, index: Int, sourceRoute: String? = null) =
        playNow { playBiliAudioAndOpenNowPlayingWithSource(videos, index, sourceRoute) }

    fun playShuffled(songs: List<SongItem>, sourceRoute: String? = null) {
        if (songs.isEmpty()) return
        PlayerManager.setShuffle(true)
        play(songs, playAllStartIndex(songs, shuffled = true), sourceRoute)
    }

    /** B 站视频可能分好几段，先查一下再决定是直接播放还是让用户挑一段 */
    fun playBili(videos: List<BiliVideoItem>, index: Int, sourceRoute: String? = null) {
        val video = videos.getOrNull(index) ?: return
        askForPart(video, sourceRoute) { playVideos(videos, index, sourceRoute) }
    }

    /** 搜到的视频只有编号；不分段时按 [playWhole] 播放整个列表 */
    fun playBiliSong(song: SongItem, playWhole: () -> Unit) =
        askForPart(BiliVideoItem(song.id, "", song.name, song.artist, 0L, song.coverUrl.orEmpty(), 0), sourceRoute = null, playWhole)

    private fun askForPart(video: BiliVideoItem, sourceRoute: String?, playWhole: () -> Unit) {
        if (offlineMode) return playWhole()
        partLookup.start(video, onParts = { showBiliParts(it, video.coverUrl, sourceRoute) }, playWhole)
    }

    private fun showBiliParts(info: VideoBasicInfo, coverUrl: String, sourceRoute: String?) =
        panels.show(title = context.getString(AppR.string.tv_bili_parts), subtitle = info.title) {
            BigBiliPartsPanel(info) { part ->
                panels.close()
                playNow { playBiliPartsAndOpenNowPlayingWithSource(info, part, coverUrl.ifBlank { info.coverUrl }, sourceRoute) }
            }
        }

    fun showSongMenu(song: SongItem) = panels.show(song.displayName(), song.displayArtist()) { BigSongMenu(song, this@BigEnvironment) }

    fun tell(message: String) = AppFeedback.showToast(context, message)
}

internal val LocalBigScreen = staticCompositionLocalOf<BigEnvironment> { error("TV environment has not been provided") }

/** 和手机界面共用同一份“继续播放”记录 */
private fun recordBigOpen(collection: BigCollection) {
    val entry = bigUsageEntry(collection) ?: return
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
internal fun bigUsageEntry(collection: BigCollection): UsageEntry? = when (collection) {
    is BigCollection.Netease -> with(collection.playlist) { usage(id, name, picUrl, trackCount, "netease") }
    is BigCollection.NeteaseAlbum -> with(collection.album) { usage(id, name, picUrl, size, "neteaseAlbum") }
    is BigCollection.Bili -> with(collection.playlist) {
        usage(mediaId, title, coverUrl, count, "bili").copy(fid = fid, mid = mid, subtype = kind.name, subtitle = subtitle)
    }
    is BigCollection.YouTube -> with(collection.playlist) {
        usage(stableYouTubeMusicId(playlistId.ifBlank { browseId }), title, coverUrl, trackCount, "youtubeMusic")
            .copy(browseId = browseId, playlistId = playlistId)
    }
    is BigCollection.Podcast -> with(collection.radio) { usage(id, name, coverUrl, programCount, PlaylistUsageRepository.SOURCE_NETEASE_PODCAST) }
    is BigCollection.Local -> usage(collection.playlistId, collection.title, collection.coverUrl, collection.songCount, PlaylistUsageRepository.SOURCE_LOCAL)
    else -> null
}

private fun usage(id: Long, name: String, cover: String?, tracks: Int, source: String) =
    UsageEntry(id = id, name = name, picUrl = cover, trackCount = tracks, source = source, lastOpened = 0L, openCount = 0)

/** “继续播放”里的一项对应的歌单；来自更新版本、这里不认识的来源返回空 */
internal fun bigCollectionOf(entry: UsageEntry, context: Context?): BigCollection? = when (val item = recentSelectedItem(entry, context)) {
    is HomeSelectedItem.Netease -> BigCollection.Netease(item.playlist)
    is HomeSelectedItem.NeteaseAlbumList -> BigCollection.NeteaseAlbum(item.album)
    is HomeSelectedItem.Local -> BigCollection.Local(item.playlistId, entry.name, entry.picUrl, entry.trackCount)
    is HomeSelectedItem.LocalArtist -> BigCollection.LocalArtist(item.artistName)
    is HomeSelectedItem.Bili -> BigCollection.Bili(item.playlist)
    is HomeSelectedItem.YouTubeMusic -> BigCollection.YouTube(item.playlist)
    is HomeSelectedItem.Podcast -> BigCollection.Podcast(item.radio)
    else -> null
}
