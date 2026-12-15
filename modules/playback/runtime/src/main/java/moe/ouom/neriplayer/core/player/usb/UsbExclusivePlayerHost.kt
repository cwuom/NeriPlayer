package moe.ouom.neriplayer.core.player.usb

import android.content.Context
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.data.model.playback.AudioDevice
import moe.ouom.neriplayer.data.model.playback.PlaybackSoundConfig
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusivePreferences

internal interface UsbExclusivePlayerHost {
    val applicationContext: Context
    val usbExclusivePlaybackEnabled: Boolean
    val usbExclusivePreferences: UsbExclusivePreferences
    val appInForeground: Boolean
    val allowMixedPlaybackEnabled: Boolean
    val playbackSoundConfig: PlaybackSoundConfig
    val listenTogetherSyncPlaybackRate: Float
    val systemAudioReleaseInProgress: Boolean
    val currentAudioDeviceFlow: StateFlow<AudioDevice?>
    val isPlayingFlow: StateFlow<Boolean>

    fun isPlayerInitialized(): Boolean
    fun isTransportActiveWithoutInitialization(): Boolean
    fun shouldStartUsbExclusiveTransportFromSink(): Boolean
    fun pauseForUsbExclusiveFocusLoss(change: Int)
    fun isRecentUsbExclusiveFocusDisruption(): Boolean
    fun applyAudioFocusPolicy()
    fun markUsbExclusivePlaybackPreparing(preparing: Boolean, reason: String)
    fun markUsbExclusiveNativePathActive(reason: String)
    fun retryUsbExclusivePlayback(reason: String)
    fun scheduleUsbExclusiveTransportRecovery(reason: String)
    fun recoverUsbExclusivePlaybackIfUnhealthy(reason: String, forceRecovery: Boolean): Boolean
    fun tryRecoverUsbExclusivePlaybackAfterNativeTransferFailure(reason: String, runtimeReport: String): Boolean
    fun stopPlaybackAfterUsbExclusiveNativeFailure(reason: String)
    fun scheduleUsbAudioSinkReconfiguration(
        reason: String,
        allowWhilePlaybackActive: Boolean = false,
        bypassCooldown: Boolean = false
    )
    fun localizedString(resId: Int): String
    fun postFormatWarning(event: PlayerEvent.ShowError)
}
