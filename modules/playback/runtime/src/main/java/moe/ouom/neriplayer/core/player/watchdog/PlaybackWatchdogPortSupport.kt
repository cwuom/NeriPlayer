package moe.ouom.neriplayer.core.player.watchdog

import moe.ouom.neriplayer.core.player.url.PlaybackUrlEventsPort
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.common.R as CoreCommonR

internal fun readWatchdogBufferedDurationMs(port: PlaybackWatchdogPort): Long =
    runCatching { port.player().totalBufferedDuration.coerceAtLeast(0L) }.getOrDefault(0L)

internal fun postWatchdogPlaybackFailedError(port: PlaybackUrlEventsPort, errorCode: String) {
    port.postPlayerEvent(
        PlayerEvent.ShowError(port.getLocalizedString(CoreCommonR.string.player_playback_failed_with_code, errorCode))
    )
}
