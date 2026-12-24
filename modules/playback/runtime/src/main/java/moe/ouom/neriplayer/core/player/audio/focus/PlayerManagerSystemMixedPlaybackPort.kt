package moe.ouom.neriplayer.core.player.audio.focus

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.audio.output.BackgroundAudioAnchor
import moe.ouom.neriplayer.core.player.usb.path.UsbExclusiveAudioPathTracker
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.usb.UsbExclusiveAudioPathState

internal object PlayerManagerSystemMixedPlaybackPort : SystemMixedPlaybackPort {
    override fun allowsMixedPlayback(): Boolean = PlayerManager.playerPreferences.output.allowMixedPlaybackEnabled

    override fun isPlaying(): Boolean = PlayerManager.isPlayerInitialized() && PlayerManager.player.isPlaying

    override fun ownMediaPlaybackCount(): Int = playerTrackCount() + BackgroundAudioAnchor.playingCount

    // USB 独占直接写设备，不占用系统的播放列表
    private fun playerTrackCount(): Int {
        val path = UsbExclusiveAudioPathTracker.state.value.effectivePath
        return if (path == UsbExclusiveAudioPathState.EFFECTIVE_NATIVE_USB) 0 else 1
    }

    override fun pauseForOtherApp() = PlayerManager.pauseImpl(
        commandSource = PlaybackCommandSource.REMOTE_SYNC,
        allowFadeOut = false,
        debugReason = "other_app_started_playing"
    )
}
