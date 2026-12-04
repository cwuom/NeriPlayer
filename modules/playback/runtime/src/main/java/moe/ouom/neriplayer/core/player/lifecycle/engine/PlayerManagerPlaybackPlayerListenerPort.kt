package moe.ouom.neriplayer.core.player.lifecycle.engine

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.playback.playImpl
import moe.ouom.neriplayer.core.player.playback.startProgressUpdates
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource

internal object PlayerManagerPlaybackPlayerListenerPort : PlaybackPlayerListenerPort {
    override fun startProgressUpdates() = PlayerManager.startProgressUpdates()
    override fun stopProgressUpdates() = PlayerManager.stopProgressUpdates()
    override fun handleTrackEndedIfNeeded(source: String) = PlayerManager.handleTrackEndedIfNeeded(source)
    override fun playImpl(commandSource: PlaybackCommandSource, allowFadeIn: Boolean) =
        PlayerManager.playImpl(commandSource = commandSource, allowFadeIn = allowFadeIn)
    override fun syncExoRepeatMode() = PlayerManager.syncExoRepeatMode()
    override fun syncPlaybackStatsEnginePlayingState(isPlaying: Boolean) =
        PlayerManager.syncPlaybackStatsEnginePlayingState(isPlaying)
}
