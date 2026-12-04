package moe.ouom.neriplayer.core.player.playback.start

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.lifecycle.clearUsbExclusiveInterruptedPlaybackIntent
import moe.ouom.neriplayer.core.player.lifecycle.prepareUsbExclusiveRouteForManualPlayback
import moe.ouom.neriplayer.core.player.lifecycle.updateAudioOffloadPreferences

internal object PlayerManagerPlaybackLifecyclePort : PlaybackLifecyclePort {
    override fun ensureInitialized() = PlayerManager.ensureInitialized()

    override fun clearUsbExclusiveInterruptedPlaybackIntent(reason: String) =
        PlayerManager.clearUsbExclusiveInterruptedPlaybackIntent(reason)

    override fun prepareUsbExclusiveRouteForManualPlayback(reason: String): Boolean =
        PlayerManager.prepareUsbExclusiveRouteForManualPlayback(reason)

    override fun updateAudioOffloadPreferences(reason: String) =
        PlayerManager.updateAudioOffloadPreferences(reason)
}
