package moe.ouom.neriplayer.ui.playback.visual

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackDislikes

/** 切歌时要跳过的歌变了就换一个值，按队列找前后几首的地方拿它当键 */
@Composable
internal fun rememberSkippedSongs(): Any? {
    val dislikes = PlaybackDislikes.installed ?: return null
    val blocked by dislikes.blocked.collectAsStateWithLifecycle()
    return blocked
}
