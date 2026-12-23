package moe.ouom.neriplayer.core.player.report

import moe.ouom.neriplayer.core.player.runtime.report.PlatformPlayReportEvent
import moe.ouom.neriplayer.data.identity.neteaseSongIdOfLocalCopyOrNull
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.comments.CommentPlatform
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.comments.resolveCommentSource

private const val SCROBBLE_MIN_LISTEN_MS = 30_000L

internal data class PlayHistorySyncFlags(
    val netease: Boolean = false,
    val bili: Boolean = false,
    val server: Boolean = false
) {
    val any: Boolean get() = netease || bili || server
}

internal sealed interface PlatformPlayHistoryTarget {
    data class Netease(val songId: Long) : PlatformPlayHistoryTarget
    /** B 站歌曲可能带历史打包 id，真实 aid/cid 交给播放侧同一套解析逻辑确认 */
    data object Bili : PlatformPlayHistoryTarget
    data class Server(val ref: ServerSongRef) : PlatformPlayHistoryTarget
}

/**
 * 复用评论来源的平台判定：网易云歌曲即使音频回退到其他来源，也只记到网易云这首歌上；
 * 音乐服务器歌曲直接按 [ServerSongRef] 归属到对应服务器账号。
 * 本地音乐库里带网易云来源标记的文件没有评论来源，但听的仍是那首歌，同样记到它上面。
 */
internal fun platformPlayHistoryTarget(song: SongItem): PlatformPlayHistoryTarget? {
    ServerSongRef.from(song)?.let { return PlatformPlayHistoryTarget.Server(it) }
    val source = resolveCommentSource(song)
        ?: return song.neteaseSongIdOfLocalCopyOrNull()?.let(PlatformPlayHistoryTarget::Netease)
    return when (source.platform) {
        CommentPlatform.NETEASE -> PlatformPlayHistoryTarget.Netease(source.resourceId)
        CommentPlatform.BILIBILI -> PlatformPlayHistoryTarget.Bili
        // 模组音源的歌由模组自己上报
        CommentPlatform.MOD -> null
    }
}

/**
 * 网易云只认一次像样的收听：至少听 30 秒；短歌播完且听过一半也算，
 * 来回切歌产生的几秒试听不上报，避免污染听歌排行。
 */
internal fun shouldScrobbleNetease(event: PlatformPlayReportEvent): Boolean =
    shouldScrobbleFinishedTrack(event)

/**
 * 音乐服务器（Subsonic / OpenSubsonic）复用同样的有效收听阈值，
 * 避免短暂试听或切歌污染最近播放与常听榜单。
 */
internal fun shouldScrobbleServer(event: PlatformPlayReportEvent): Boolean =
    shouldScrobbleFinishedTrack(event)

private fun shouldScrobbleFinishedTrack(event: PlatformPlayReportEvent): Boolean {
    if (event !is PlatformPlayReportEvent.Finished) return false
    if (event.listenedMs >= SCROBBLE_MIN_LISTEN_MS) return true
    val durationMs = event.song.durationMs
    return event.completed && durationMs > 0L && event.listenedMs * 2 >= durationMs
}
