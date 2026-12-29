package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import moe.ouom.neriplayer.core.player.PlayerScriptPort
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.playback.gesture.CoverSteps
import moe.ouom.neriplayer.ui.screen.nowplaying.NowPlayingPlaybackSource

/** 左右滑动封面时怎样换歌。为 null 时应用自己不换，封面也拖不动 */
internal val LocalCoverSongSwitch = compositionLocalOf<CoverSongSwitch?> { null }

/** 在房间里说清楚要哪一首，见 [PlayerScriptPort.pickInRoom]；平时就是上一首和下一首 */
@Stable
internal class CoverSongSwitch(
    private val source: NowPlayingPlaybackSource,
    private val pickInRoom: (SongItem, Int) -> Boolean = PlayerScriptPort::pickInRoom
) {
    /** [shown] 是画面上正在放的那一首 */
    fun steps(shown: () -> SongItem?) = CoverSteps({ distance -> shown()?.let { source.hasSongBeside(it, distance) } == true }) { forward, distance ->
        val picked = shown()?.let { pickInRoom(it, distance) } == true
        if (!picked) if (forward) source.next() else source.previous()
    }
}

/** 房间不让自己换歌时，[allowed] 是 false */
@Composable
internal fun rememberCoverSongSwitch(source: NowPlayingPlaybackSource, allowed: Boolean): CoverSongSwitch? =
    remember(source, allowed) { if (allowed) CoverSongSwitch(source) else null }
