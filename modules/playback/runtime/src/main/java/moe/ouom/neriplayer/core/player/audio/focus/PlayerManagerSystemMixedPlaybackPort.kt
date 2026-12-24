package moe.ouom.neriplayer.core.player.audio.focus

import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.output.BackgroundAudioAnchor
import moe.ouom.neriplayer.core.player.audio.output.PlayerManagerPlaybackTransportPort
import moe.ouom.neriplayer.core.player.usb.path.UsbExclusiveAudioPathTracker
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveAudioPathState

internal object PlayerManagerSystemMixedPlaybackPort : SystemMixedPlaybackPort {
    override fun allowsMixedPlayback(): Boolean = PlayerManager.playerPreferences.output.allowMixedPlaybackEnabled

    override fun isPlaying(): Boolean = PlayerManager.isPlayerInitialized() && PlayerManager.player.isPlaying

    override fun silentAnchorCount(): Int = BackgroundAudioAnchor.playingCount

    // USB 独占直接写设备，不占用系统的播放列表
    override fun playerSoundCount(): Int {
        val path = UsbExclusiveAudioPathTracker.state.value.effectivePath
        return if (path == UsbExclusiveAudioPathState.EFFECTIVE_NATIVE_USB) 0 else 1
    }

    override fun givePlayerFocusBack() = PlayerManagerPlaybackTransportPort.setAudioAttributes(handleFocus = false)

    @OptIn(UnstableApi::class)
    override fun runInPlayerOrder(action: () -> Unit) {
        Handler(PlayerManager.player.playbackLooper).post(action)
    }

    override fun holdsUsbFocus(): Boolean = StartupAudioFocusController.holdsUsbExclusiveFocus()

    override fun pauseForOtherApp() = PlayerManager.pauseImpl(
        commandSource = PlaybackCommandSource.REMOTE_SYNC,
        allowFadeOut = false,
        debugReason = "other_app_started_playing"
    )
}
