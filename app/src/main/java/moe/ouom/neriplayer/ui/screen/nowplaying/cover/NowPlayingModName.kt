package moe.ouom.neriplayer.ui.screen.nowplaying.cover

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.mapNotNull
import moe.ouom.neriplayer.ui.component.playback.PlaybackSourceType
import moe.ouom.neriplayer.ui.screen.nowplaying.LocalNowPlayingPlaybackSource

/**
 * 正在提供音频的模组叫什么，内置平台返回 null
 *
 * 切歌时播放信息会先清空，封面上的标签晚一点才换，这段时间继续用原来的名字
 */
@Composable
internal fun nowPlayingModName(source: PlaybackSourceType): String? {
    if (source != PlaybackSourceType.MOD) return null
    val info = LocalNowPlayingPlaybackSource.current.currentPlaybackAudioInfoFlow
    val names = remember(info) { info.mapNotNull { it?.sourceName } }
    val name by names.collectAsStateWithLifecycle(initialValue = info.value?.sourceName)
    return name
}
