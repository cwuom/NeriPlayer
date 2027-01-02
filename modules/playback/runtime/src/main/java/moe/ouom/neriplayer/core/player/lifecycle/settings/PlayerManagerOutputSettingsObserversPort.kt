package moe.ouom.neriplayer.core.player.lifecycle.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.spatial.SpatialAudio
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusivePreferences

internal object PlayerManagerOutputSettingsObserversPort : OutputSettingsObserversPort {
    override fun handleUsbExclusivePlaybackSettingChanged(enabled: Boolean) =
        PlayerManager.handleUsbExclusivePlaybackSettingChanged(enabled)

    override fun handleUsbExclusivePreferencesChanged(preferences: UsbExclusivePreferences) =
        PlayerManager.usbPlaybackRouteOwner.changePreferences(preferences)

    override fun clearUsbExclusiveInterruptedPlaybackIntent(reason: String) =
        PlayerManager.usbInterruptedPlaybackOwner.clear(reason)

    override fun isUsbExclusiveNativePlaybackStable(): Boolean =
        PlayerManager.isUsbExclusiveNativePlaybackStable()

    override fun applyAudioFocusPolicy() =
        PlayerManager.applyAudioFocusPolicy()

    override fun applyCompatiblePlayback() = PlayerManager.applyCompatiblePlayback()
    override fun followSpatialAudio(scope: CoroutineScope, enabled: Flow<Boolean>) = SpatialAudio.follow(scope, enabled)

    override fun applySpatialAudio() {
        SpatialAudio.onSwitched()
        PlayerManager.updateAudioOffloadPreferences("spatial_audio")
    }
}
