package moe.ouom.neriplayer.core.player.mods

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModFailure
import moe.ouom.neriplayer.data.model.extension.PlaybackLimit

/** 一首歌放不了，应用自己的办法都试过了。来源说过为什么时在 [limit] 里 */
class SongFailure(val song: SongItem, val reason: ModFailure, val limit: PlaybackLimit? = null)

/** 模组给 [songKey] 这首歌写的两行字，显示在通知、锁屏和车机上。null 表示这一行照旧 */
data class NowPlayingText(val songKey: String, val title: String?, val subtitle: String?)

/** 播放器和模组之间只传消息的地方。没有模组订阅时没有人在听，也没有人写 */
object PlayerModSignals {
    private val failed = MutableSharedFlow<SongFailure>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val failures: SharedFlow<SongFailure> = failed.asSharedFlow()

    /** 换了歌以后还留着的是上一首的，要先对过 [NowPlayingText.songKey] 再用 */
    val nowPlayingText = MutableStateFlow<NowPlayingText?>(null)

    internal fun onSongFailed(song: SongItem, reason: ModFailure, limit: PlaybackLimit? = null) {
        failed.tryEmit(SongFailure(song, reason, limit))
    }
}
