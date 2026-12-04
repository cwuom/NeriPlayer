package moe.ouom.neriplayer.core.player.lifecycle.settings

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.lifecycle.clearUsbExclusiveInterruptedPlaybackIntent
import moe.ouom.neriplayer.core.player.lifecycle.handleUsbExclusivePlaybackSettingChanged
import moe.ouom.neriplayer.core.player.lifecycle.handleUsbExclusivePreferencesChanged
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusivePreferences

internal object PlayerManagerOutputSettingsObserversPort : OutputSettingsObserversPort {
    override fun handleUsbExclusivePlaybackSettingChanged(enabled: Boolean) =
        PlayerManager.handleUsbExclusivePlaybackSettingChanged(enabled)

    override fun handleUsbExclusivePreferencesChanged(preferences: UsbExclusivePreferences) =
        PlayerManager.handleUsbExclusivePreferencesChanged(preferences)

    override fun clearUsbExclusiveInterruptedPlaybackIntent(reason: String) =
        PlayerManager.clearUsbExclusiveInterruptedPlaybackIntent(reason)

    override fun isUsbExclusiveNativePlaybackStable(): Boolean =
        PlayerManager.isUsbExclusiveNativePlaybackStable()

    override fun applyAudioFocusPolicy() =
        PlayerManager.applyAudioFocusPolicy()
}
