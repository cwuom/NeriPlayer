package moe.ouom.neriplayer.core.player.service.lyrics.coloros

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.mods.PlayerModSignals

/** ColorOS 的锁屏歌词和模组写的两行字都在会话的元数据里，变了就重新发布一次 */
internal fun CoroutineScope.observeColorOsLyricMetadata(
    timeline: StateFlow<ColorOsLyricTimeline?>,
    enabled: StateFlow<Boolean>,
    onChanged: () -> Unit,
): Job = launch {
    combine(timeline, enabled, PlayerModSignals.nowPlayingText) { snapshot, outputEnabled, text -> Triple(snapshot, outputEnabled, text) }
        .collect {
            try {
                onChanged()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                NPLogger.e("NERI-APS", "ColorOS lyric metadata handler failed", error)
            }
        }
}
