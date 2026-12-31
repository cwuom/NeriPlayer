package moe.ouom.neriplayer.kmp.playback

import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.Song

/** 取流和续播的偏好，由界面整份交过来；默认值和安卓一致 */
data class PlaybackOptions(
    val netease: AudioQuality = AudioQuality.HIGH,
    val bilibili: AudioQuality = AudioQuality.HIGH,
    val youtube: AudioQuality = AudioQuality.HIGH,
    /** 重新打开后从上次的位置接着放，关掉就从头放 */
    val keepsPosition: Boolean = true,
    /** 重新打开后还是上次的循环和随机 */
    val keepsMode: Boolean = true,
    /** 十五分钟以上的内容记住听到哪 */
    val resumesLongItems: Boolean = true,
    /** 跳过哔哩哔哩视频里的片头、赞助和闲聊 */
    val skipsSegments: Boolean = false,
    /** 私人漫游不放「不喜欢」名单里的歌，切歌时也跳过它们。心动模式总是按名单来 */
    val skipsDisliked: Boolean = true,
    /** 网易云的歌没有权限时，先找本地有没有同一首 */
    val findsLocalSource: Boolean = false,
    /** 再去哔哩哔哩找 */
    val findsBiliSource: Boolean = false,
    /** 把听过的歌告诉平台，下面三个默认都关 */
    val reportsNetease: Boolean = false,
    val reportsBilibili: Boolean = false,
    val reportsServers: Boolean = false,
    /** 省着用流量：离结束约半分钟才准备下一首，中途切歌时不会白下 */
    val preparesLate: Boolean = false
) {
    fun quality(platform: Platform): AudioQuality = when (platform) {
        Platform.BILIBILI -> bilibili
        Platform.YOUTUBE -> youtube
        else -> netease
    }

    /** 只换 [platform] 的音质 */
    internal fun with(platform: Platform, quality: AudioQuality): PlaybackOptions = when (platform) {
        Platform.BILIBILI -> copy(bilibili = quality)
        Platform.YOUTUBE -> copy(youtube = quality)
        else -> copy(netease = quality)
    }

    internal val sources: List<Any> get() = listOf(netease, bilibili, youtube, findsLocalSource, findsBiliSource)
}

/** 一首歌从开始放到换歌，单曲循环的每一遍各算一次。只在主线程改 */
internal class PlaySession(val song: Song, var stream: ResolvedStream, val startedAtMs: Long) {
    /** 真正听的时间，不含拖动和暂停 */
    var heardMs = 0f
    var positionMs = 0L
    var durationMs = song.durationMs

    val isNearEnd: Boolean get() = isNearEnd(positionMs, durationMs)
}

private const val NEAR_END_MS = 3_000L

internal fun isNearEnd(positionMs: Long, durationMs: Long): Boolean = durationMs > 0 && positionMs >= durationMs - NEAR_END_MS

/** 旁听播放过程，不能影响播放。回调都在主线程 */
internal interface PlaybackWatcher {
    fun onHeard(session: PlaySession)
    fun onPaused(session: PlaySession)
    fun onFinished(session: PlaySession, completed: Boolean)
}
