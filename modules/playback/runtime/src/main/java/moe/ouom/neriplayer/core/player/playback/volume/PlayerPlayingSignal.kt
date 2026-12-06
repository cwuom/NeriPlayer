package moe.ouom.neriplayer.core.player.playback.volume

import androidx.media3.common.Player
import kotlinx.coroutines.CompletableDeferred

/** 必须在播放器线程调用；监听在等到播放或协程取消后都会移除 */
internal suspend fun Player.awaitPlaying() {
    if (isPlaying) return
    val started = CompletableDeferred<Unit>()
    val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) started.complete(Unit)
        }
    }
    addListener(listener)
    try {
        started.await()
    } finally {
        removeListener(listener)
    }
}
