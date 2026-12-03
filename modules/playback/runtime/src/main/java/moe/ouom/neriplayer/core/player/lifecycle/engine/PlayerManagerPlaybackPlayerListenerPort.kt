package moe.ouom.neriplayer.core.player.lifecycle.engine

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource

internal object PlayerManagerPlaybackPlayerListenerPort : PlaybackPlayerListenerPort {
    override fun startProgressUpdates() = PlayerManager.progressUpdates.startProgressUpdates()
    override fun stopProgressUpdates() = PlayerManager.progressUpdates.stopProgressUpdatesImpl()
    override fun handleTrackEndedIfNeeded(source: String) = PlayerManager.queueNavigation.handleTrackEndedIfNeededImpl(source)
    override fun playImpl(commandSource: PlaybackCommandSource, allowFadeIn: Boolean) =
        PlayerManager.playbackTransport.playImpl(commandSource = commandSource, allowFadeIn = allowFadeIn)
    override fun syncExoRepeatMode() = PlayerManager.syncExoRepeatMode()
    override fun syncPlaybackStatsEnginePlayingState(isPlaying: Boolean) =
        PlayerManager.syncPlaybackStatsEnginePlayingState(isPlaying)
}
