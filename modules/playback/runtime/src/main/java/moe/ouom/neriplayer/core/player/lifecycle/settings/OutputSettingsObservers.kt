package moe.ouom.neriplayer.core.player.lifecycle.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.audio.focus.StartupAudioFocusController
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerRuntimeSession
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.usb.system.UsbExclusiveSystemSoundGuard
import moe.ouom.neriplayer.data.model.playback.spatial.SpatialTastesCodec
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusivePreferences
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.SettingsRepository

internal class OutputSettingsObservers(
    private val engine: PlayerEngineHandles,
    private val runtimeSession: PlayerRuntimeSession,
    private val playerPreferences: PlayerPreferencesOwner,
    private val settingsRepo: () -> SettingsRepository,
    private val port: OutputSettingsObserversPort
) {
    internal fun observeUsbKeepAliveSetting() {
        runtimeSession.ioScope.launch {
            settingsRepo().usbExclusiveFloatingKeepAliveFlow.collect { enabled ->
                playerPreferences.updateOutput { it.copy(usbExclusiveFloatingKeepAliveEnabled = enabled) }
            }
        }
    }

    internal fun observeAudioOutputSettings() {
        runtimeSession.ioScope.launch {
            settingsRepo().stopOnBluetoothDisconnectFlow.collect { enabled ->
                playerPreferences.updateOutput { it.copy(stopOnBluetoothDisconnectEnabled = enabled) }
            }
        }
        runtimeSession.ioScope.launch {
            settingsRepo().usbExclusivePlaybackFlow.collect { enabled ->
                runtimeSession.mainScope.launch {
                    port.handleUsbExclusivePlaybackSettingChanged(enabled)
                }
            }
        }
        runtimeSession.ioScope.launch {
            settingsRepo().usbExclusivePreferencesFlow.collect { preferences ->
                runtimeSession.mainScope.launch {
                    port.handleUsbExclusivePreferencesChanged(preferences)
                }
            }
        }
        runtimeSession.ioScope.launch {
            settingsRepo().allowMixedPlaybackFlow.collect { enabled ->
                playerPreferences.updateOutput { it.copy(allowMixedPlaybackEnabled = enabled) }
                if (enabled) {
                    port.clearUsbExclusiveInterruptedPlaybackIntent("allow_mixed_playback_enabled")
                    StartupAudioFocusController.release("allow_mixed_playback_enabled")
                    UsbExclusiveSystemSoundGuard.forceRelease(
                        engine.application,
                        "allow_mixed_playback_enabled"
                    )
                } else if (port.isUsbExclusiveNativePlaybackStable()) {
                    UsbExclusiveSystemSoundGuard.activate(
                        engine.application,
                        "allow_mixed_playback_disabled"
                    )
                }
                port.applyAudioFocusPolicy()
            }
        }
        observeCompatiblePlayback()
        observeSpatialAudio()
    }

    private fun observeSpatialAudio() {
        val enabling = settingsRepo().settingFlow(AutoSettingsSchema.playback.spatialAudioEnabled)
        port.followSpatialAudio(runtimeSession.ioScope, enabling)
        runtimeSession.ioScope.launch {
            enabling.collect { enabled ->
                val previous = playerPreferences.updateOutput { it.copy(spatialAudioEnabled = enabled) }
                if (previous.spatialAudioEnabled != enabled) runtimeSession.mainScope.launch { port.applySpatialAudio() }
            }
        }
        // 播放线程每次收声音时都会看，不用另外通知
        runtimeSession.ioScope.launch {
            settingsRepo().settingFlow(AutoSettingsSchema.playback.spatialAppRenderEnabled).collect { enabled ->
                playerPreferences.updateOutput { it.copy(spatialAppRenderEnabled = enabled) }
            }
        }
        runtimeSession.ioScope.launch {
            settingsRepo().settingFlow(AutoSettingsSchema.playback.spatialTaste).collect { raw ->
                playerPreferences.updateOutput { it.copy(spatialTastes = SpatialTastesCodec.decode(raw)) }
            }
        }
    }

    private fun observeCompatiblePlayback() {
        runtimeSession.ioScope.launch {
            settingsRepo().settingFlow(AutoSettingsSchema.playback.compatiblePlaybackEnabled).collect { enabled ->
                val previous = playerPreferences.updateOutput { it.copy(compatiblePlaybackEnabled = enabled) }
                if (previous.compatiblePlaybackEnabled != enabled) {
                    runtimeSession.mainScope.launch { port.applyCompatiblePlayback() }
                }
            }
        }
    }
}

internal interface OutputSettingsObserversPort {
    fun handleUsbExclusivePlaybackSettingChanged(enabled: Boolean)
    fun handleUsbExclusivePreferencesChanged(preferences: UsbExclusivePreferences)
    fun clearUsbExclusiveInterruptedPlaybackIntent(reason: String)
    fun isUsbExclusiveNativePlaybackStable(): Boolean
    fun applyAudioFocusPolicy()
    fun applyCompatiblePlayback()
    fun followSpatialAudio(scope: CoroutineScope, enabled: Flow<Boolean>)
    fun applySpatialAudio()
}
