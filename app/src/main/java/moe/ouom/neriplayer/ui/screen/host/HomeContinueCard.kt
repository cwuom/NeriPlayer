package moe.ouom.neriplayer.ui.screen.host

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.playback.start.PlaybackStartWatch
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.stats.UsageEntry
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem

/** 当前页面是从「继续播放」的哪张卡片点进来的，切走标签页再回来也要记得 */
internal data class ContinueCard(val id: Long, val source: String, val subtype: String?) {
    constructor(entry: UsageEntry) : this(entry.id, entry.source, entry.subtype)

    /** 排到「继续播放」最前面 */
    fun markPlayed() = AppContainer.launchBackgroundIo {
        AppContainer.playlistUsageRepo.markPlayed(id, source, subtype)
    }
}

internal val continueCardSaver: Saver<ContinueCard?, Any> = listSaver<ContinueCard?, Any?>(
    save = { card -> card?.run { listOf(id, source, subtype) }.orEmpty() },
    restore = { (id, source, subtype) -> ContinueCard(id as Long, source as String, subtype as String?) }
)

/**
 * 首页打开的歌单、专辑和播客页都从这里发起播放，真的要放了才调用 [onStarting]：一起听的房间可能不让换歌，音量太大时用户也可能取消。
 *
 * 不能靠“正在放的歌变了”来判断：别的歌单自己切到下一首时，歌也会变
 */
internal class HomePagePlayback(
    private val onStarting: () -> Unit,
    private val playSongs: (List<SongItem>, Int, String?) -> Unit,
    private val playVideos: (List<BiliVideoItem>, Int, String?) -> Unit,
    private val playParts: (VideoBasicInfo, Int, String, String?) -> Unit
) {
    fun songs(songs: List<SongItem>, index: Int, sourceRoute: String? = null) {
        PlaybackStartWatch.during(onStarting) { playSongs(songs, index, sourceRoute) }
    }

    fun videos(videos: List<BiliVideoItem>, index: Int, sourceRoute: String? = null) {
        PlaybackStartWatch.during(onStarting) { playVideos(videos, index, sourceRoute) }
    }

    fun parts(video: VideoBasicInfo, index: Int, coverUrl: String, sourceRoute: String?) {
        PlaybackStartWatch.during(onStarting) { playParts(video, index, coverUrl, sourceRoute) }
    }
}

/** 一直给出同一个，首页重组时详情页不用跟着重画 */
@Composable
internal fun rememberHomePagePlayback(
    onStarting: () -> Unit,
    playSongs: (List<SongItem>, Int, String?) -> Unit,
    playVideos: (List<BiliVideoItem>, Int, String?) -> Unit,
    playParts: (VideoBasicInfo, Int, String, String?) -> Unit
): HomePagePlayback = remember(onStarting, playSongs, playVideos, playParts) {
    HomePagePlayback(onStarting, playSongs, playVideos, playParts)
}
