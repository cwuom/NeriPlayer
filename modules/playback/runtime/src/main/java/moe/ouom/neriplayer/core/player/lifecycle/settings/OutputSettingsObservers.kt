package moe.ouom.neriplayer.core.player.lifecycle.settings

import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.focus.StartupAudioFocusController
import moe.ouom.neriplayer.core.player.host.settingsRepo
import moe.ouom.neriplayer.core.player.lifecycle.clearUsbExclusiveInterruptedPlaybackIntent
import moe.ouom.neriplayer.core.player.lifecycle.handleUsbExclusivePlaybackSettingChanged
import moe.ouom.neriplayer.core.player.lifecycle.handleUsbExclusivePreferencesChanged
import moe.ouom.neriplayer.core.player.usb.system.UsbExclusiveSystemSoundGuard

internal fun PlayerManager.observeUsbKeepAliveSetting() {
    ioScope.launch {
        settingsRepo.usbExclusiveFloatingKeepAliveFlow.collect { enabled ->
            playerPreferences.updateOutput { it.copy(usbExclusiveFloatingKeepAliveEnabled = enabled) }
        }
    }
}

internal fun PlayerManager.observeAudioOutputSettings() {
    ioScope.launch {
        settingsRepo.stopOnBluetoothDisconnectFlow.collect { enabled ->
            playerPreferences.updateOutput { it.copy(stopOnBluetoothDisconnectEnabled = enabled) }
        }
    }
    ioScope.launch {
        settingsRepo.usbExclusivePlaybackFlow.collect { enabled ->
            mainScope.launch {
                handleUsbExclusivePlaybackSettingChanged(enabled)
            }
        }
    }
    ioScope.launch {
        settingsRepo.usbExclusivePreferencesFlow.collect { preferences ->
            mainScope.launch {
                handleUsbExclusivePreferencesChanged(preferences)
            }
        }
    }
    ioScope.launch {
        settingsRepo.allowMixedPlaybackFlow.collect { enabled ->
            playerPreferences.updateOutput { it.copy(allowMixedPlaybackEnabled = enabled) }
            if (enabled) {
                clearUsbExclusiveInterruptedPlaybackIntent("allow_mixed_playback_enabled")
                StartupAudioFocusController.release("allow_mixed_playback_enabled")
                UsbExclusiveSystemSoundGuard.forceRelease(
                    application,
                    "allow_mixed_playback_enabled"
                )
            } else if (isUsbExclusiveNativePlaybackStable()) {
                UsbExclusiveSystemSoundGuard.activate(
                    application,
                    "allow_mixed_playback_disabled"
                )
            }
            applyAudioFocusPolicy()
        }
    }
}
