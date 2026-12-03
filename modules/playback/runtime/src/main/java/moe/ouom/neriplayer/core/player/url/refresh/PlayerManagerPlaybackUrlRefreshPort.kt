package moe.ouom.neriplayer.core.player.url.refresh

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.lifecycle.updateAudioOffloadPreferences
import moe.ouom.neriplayer.core.player.playback.advanceAfterPlaybackFailure
import moe.ouom.neriplayer.core.player.playback.preparePlayerForManagedStart
import moe.ouom.neriplayer.core.player.playback.startProgressUpdates
import moe.ouom.neriplayer.core.player.policy.command.PlaybackStartPlan
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource

internal object PlayerManagerPlaybackUrlRefreshPort : PlaybackUrlRefreshPort {
    override fun startProgressUpdates() = PlayerManager.startProgressUpdates()

    override fun stopPlaybackPreservingQueue(clearMediaUrl: Boolean) =
        PlayerManager.stopPlaybackPreservingQueue(clearMediaUrl)

    override fun advanceAfterPlaybackFailure(source: String) =
        PlayerManager.advanceAfterPlaybackFailure(source)

    override fun emitPlaybackCommand(type: String, source: PlaybackCommandSource, positionMs: Long, currentIndex: Int) =
        PlayerManager.emitPlaybackCommand(type = type, source = source, positionMs = positionMs, currentIndex = currentIndex)

    override fun pause(commandSource: PlaybackCommandSource) = PlayerManager.pause(commandSource = commandSource)

    override fun updateAudioOffloadPreferences(reason: String) = PlayerManager.updateAudioOffloadPreferences(reason)

    override fun preparePlayerForManagedStart(plan: PlaybackStartPlan) =
        PlayerManager.preparePlayerForManagedStart(plan)

    override fun syncExoRepeatMode() = PlayerManager.syncExoRepeatMode()
}
