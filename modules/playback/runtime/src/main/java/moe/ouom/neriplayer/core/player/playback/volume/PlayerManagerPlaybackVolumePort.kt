package moe.ouom.neriplayer.core.player.playback.volume

import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.watchdog.resetPlaybackRuntimeWatchdog
import moe.ouom.neriplayer.core.player.watchdog.schedulePlaybackRuntimeWatchdog

internal object PlayerManagerPlaybackVolumePort : PlaybackVolumePort {
    override val mainScope: CoroutineScope
        get() = PlayerManager.mainScope

    override var playerVolume: Float
        get() = PlayerManager.player.volume
        set(value) {
            PlayerManager.player.volume = value
        }

    override fun isPlayerInitialized(): Boolean = PlayerManager.isPlayerInitialized()

    override fun runPlayerActionOnMainThread(action: () -> Unit) {
        PlayerManager.runPlayerActionOnMainThread(action)
    }

    override fun currentSongName(): String? = PlayerManager.currentSongFlow.value?.name

    override fun syncPlaybackControlPlayingState() {
        PlayerManager.syncPlaybackControlPlayingState()
    }

    override fun isCastingActive(): Boolean = DlnaCastManager.isCastingActive()

    override fun isPendingMediaLoadActive(): Boolean = PlayerManager.isPendingMediaLoadActive()

    override fun isPlaying(): Boolean = PlayerManager.isPlayingFlow.value

    override fun isPlaybackActiveForRouteRestore(): Boolean = runCatching {
        PlayerManager.player.playWhenReady || PlayerManager.player.isPlaying
    }.getOrDefault(false) || PlayerManager.isPlayingFlow.value || PlayerManager.playJob?.isActive == true

    override fun shouldMuteListenTogetherListenerForAudioRouteLoss(): Boolean =
        PlayerManager.shouldMuteListenTogetherListenerForAudioRouteLoss()

    override fun resetRuntimeWatchdog(reason: String) {
        PlayerManager.resetPlaybackRuntimeWatchdog(reason = reason)
    }

    override fun scheduleRuntimeWatchdog(reason: String) {
        PlayerManager.schedulePlaybackRuntimeWatchdog(reason = reason)
    }
}
