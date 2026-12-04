package moe.ouom.neriplayer.core.player.usb

import android.content.Context
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.lifecycle.markUsbExclusiveNativePathActive
import moe.ouom.neriplayer.core.player.lifecycle.recoverUsbExclusivePlaybackIfUnhealthy
import moe.ouom.neriplayer.core.player.lifecycle.retryUsbExclusivePlayback
import moe.ouom.neriplayer.core.player.lifecycle.scheduleUsbAudioSinkReconfiguration
import moe.ouom.neriplayer.core.player.lifecycle.scheduleUsbExclusiveTransportRecovery
import moe.ouom.neriplayer.core.player.lifecycle.stopPlaybackAfterUsbExclusiveNativeFailure
import moe.ouom.neriplayer.core.player.lifecycle.tryRecoverUsbExclusivePlaybackAfterNativeTransferFailure
import moe.ouom.neriplayer.data.model.playback.AudioDevice
import moe.ouom.neriplayer.data.model.playback.PlaybackSoundConfig
import moe.ouom.neriplayer.data.model.playback.PlayerEvent
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusivePreferences

internal object PlayerManagerUsbExclusiveHostPort : UsbExclusivePlayerHost {
    override val applicationContext: Context
        get() = PlayerManager.application
    override val usbExclusivePlaybackEnabled: Boolean
        get() = PlayerManager.usbExclusivePlaybackEnabled
    override val usbExclusivePreferences: UsbExclusivePreferences
        get() = PlayerManager.playerPreferences.output.usbExclusivePreferences
    override val appInForeground: Boolean
        get() = PlayerManager.usbExclusiveAppInForeground
    override val allowMixedPlaybackEnabled: Boolean
        get() = PlayerManager.playerPreferences.output.allowMixedPlaybackEnabled
    override val playbackSoundConfig: PlaybackSoundConfig
        get() = PlayerManager.playbackSoundConfig
    override val listenTogetherSyncPlaybackRate: Float
        get() = PlayerManager.listenTogetherSyncPlaybackRate
    override val systemAudioReleaseInProgress: Boolean
        get() = PlayerManager.usbRouteTransitionOwner.systemAudioReleaseInProgress
    override val currentAudioDeviceFlow: StateFlow<AudioDevice?>
        get() = PlayerManager.currentAudioDeviceFlow
    override val isPlayingFlow: StateFlow<Boolean>
        get() = PlayerManager.isPlayingFlow

    override fun isPlayerInitialized(): Boolean = PlayerManager.isPlayerInitialized()

    override fun isTransportActiveWithoutInitialization(): Boolean =
        PlayerManager.isTransportActiveWithoutInitialization()

    override fun shouldStartUsbExclusiveTransportFromSink(): Boolean =
        PlayerManager.shouldStartUsbExclusiveTransportFromSink()

    override fun pauseForUsbExclusiveFocusLoss(change: Int) =
        PlayerManager.pauseForUsbExclusiveFocusLoss(change)

    override fun isRecentUsbExclusiveFocusDisruption(): Boolean =
        PlayerManager.isRecentUsbExclusiveFocusDisruption()

    override fun applyAudioFocusPolicy() = PlayerManager.applyAudioFocusPolicy()

    override fun markUsbExclusivePlaybackPreparing(preparing: Boolean, reason: String) =
        PlayerManager.markUsbExclusivePlaybackPreparing(preparing, reason)

    override fun markUsbExclusiveNativePathActive(reason: String) =
        PlayerManager.markUsbExclusiveNativePathActive(reason)

    override fun retryUsbExclusivePlayback(reason: String) = PlayerManager.retryUsbExclusivePlayback(reason)

    override fun scheduleUsbExclusiveTransportRecovery(reason: String) =
        PlayerManager.scheduleUsbExclusiveTransportRecovery(reason)

    override fun recoverUsbExclusivePlaybackIfUnhealthy(reason: String, forceRecovery: Boolean): Boolean =
        PlayerManager.recoverUsbExclusivePlaybackIfUnhealthy(reason, forceRecovery)

    override fun tryRecoverUsbExclusivePlaybackAfterNativeTransferFailure(
        reason: String,
        runtimeReport: String
    ): Boolean = PlayerManager.tryRecoverUsbExclusivePlaybackAfterNativeTransferFailure(reason, runtimeReport)

    override fun stopPlaybackAfterUsbExclusiveNativeFailure(reason: String) =
        PlayerManager.stopPlaybackAfterUsbExclusiveNativeFailure(reason)

    override fun scheduleUsbAudioSinkReconfiguration(
        reason: String,
        allowWhilePlaybackActive: Boolean,
        bypassCooldown: Boolean
    ) = PlayerManager.scheduleUsbAudioSinkReconfiguration(reason, allowWhilePlaybackActive, bypassCooldown)

    override fun localizedString(resId: Int): String = PlayerManager.getLocalizedString(resId)

    override fun postFormatWarning(event: PlayerEvent.ShowError) = PlayerManager.postPlayerEvent(event)
}
