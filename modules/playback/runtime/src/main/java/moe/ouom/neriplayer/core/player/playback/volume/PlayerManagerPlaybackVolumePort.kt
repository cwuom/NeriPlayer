package moe.ouom.neriplayer.core.player.playback.volume

import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager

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

    override fun isPendingMediaLoadActive(): Boolean = PlayerManager.playbackAttempt.isPendingMediaLoadActive()

    override fun isPlaying(): Boolean = PlayerManager.isPlayingFlow.value

    override suspend fun awaitPlayerPlaying() {
        // 等引擎自己的 isPlaying：对外播放态在挂起加载、投屏等场景会被别的写入者覆盖
        if (PlayerManager.isPlayerInitialized()) PlayerManager.player.awaitPlaying()
    }

    override fun isPlaybackActiveForRouteRestore(): Boolean = runCatching {
        PlayerManager.player.playWhenReady || PlayerManager.player.isPlaying
    }.getOrDefault(false) || PlayerManager.isPlayingFlow.value || PlayerManager.playbackAttempt.isPlayJobActive()

    override fun shouldMuteListenTogetherListenerForAudioRouteLoss(): Boolean =
        PlayerManager.shouldMuteListenTogetherListenerForAudioRouteLoss()

    override fun resetRuntimeWatchdog(reason: String) {
        PlayerManager.playbackRuntimeWatchdog.reset(reason = reason)
    }

    override fun scheduleRuntimeWatchdog(reason: String) {
        PlayerManager.playbackRuntimeWatchdog.schedule(reason = reason)
    }
}
