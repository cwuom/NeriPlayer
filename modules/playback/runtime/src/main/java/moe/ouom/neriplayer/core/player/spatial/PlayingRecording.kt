package moe.ouom.neriplayer.core.player.spatial

import moe.ouom.neriplayer.core.player.insight.PlayingAudio
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.insight.localAudioIdentity
import moe.ouom.neriplayer.core.player.lyrics.align.recordingIdentity
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.data.model.SongItem

/** 播放器里的这一项放的是哪份录音；跟着这一项走，切歌时不会和下一首混淆 */
internal data class PlayingRecording(
    /** 本机文件的地址 */
    val localUrl: String? = null,
    /** 自己平台上的那份录音，不分音质；换了源的是缓存键。试听片段为空 */
    val stream: String? = null,
    /** 哪首歌；结果坏了的时候，靠它让自动预处理重做这一首 */
    val song: String? = null
) {
    /** 和预处理时存结果用的名字相同 */
    suspend fun identity(): String? = localUrl?.let { localAudioIdentity(it) } ?: stream?.let(::recordingIdentity)
}

/** 找到的这份声音就是 [playing] 那份录音。刚换音源的一会儿里，两边可能不是同一份 */
internal fun PlayingAudio.isOf(song: SongItem, playing: PlayingRecording): Boolean = when (val found = ready) {
    is TrackAudio.Local -> found.uri == playing.localUrl
    else -> PlaybackMediaItemFactory.streamedRecording(song, identity) == playing
}
