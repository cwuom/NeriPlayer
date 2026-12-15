package moe.ouom.neriplayer.core.player.playback.start

import moe.ouom.neriplayer.core.player.PlayerManager

internal object PlayerManagerPlaybackLifecyclePort : PlaybackLifecyclePort {
    override fun ensureInitialized() = PlayerManager.ensureInitialized()

    override fun clearUsbExclusiveInterruptedPlaybackIntent(reason: String) =
        PlayerManager.usbInterruptedPlaybackOwner.clear(reason)

    override fun prepareUsbExclusiveRouteForManualPlayback(reason: String): Boolean =
        PlayerManager.usbPlaybackRouteOwner.prepareManualPlayback(reason)

    override fun updateAudioOffloadPreferences(reason: String) =
        PlayerManager.updateAudioOffloadPreferences(reason)
}
