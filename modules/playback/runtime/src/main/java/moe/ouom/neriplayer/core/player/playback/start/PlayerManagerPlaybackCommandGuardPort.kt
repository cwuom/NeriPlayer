package moe.ouom.neriplayer.core.player.playback.start

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource

internal object PlayerManagerPlaybackCommandGuardPort : PlaybackCommandGuardPort {
    override fun shouldBlockLocalRoomControl(commandSource: PlaybackCommandSource): Boolean =
        PlayerManager.shouldBlockLocalRoomControl(commandSource)

    override fun shouldBlockLocalSongSwitch(song: SongItem, commandSource: PlaybackCommandSource): Boolean =
        PlayerManager.shouldBlockLocalSongSwitch(song, commandSource)

    override fun requestUsbExclusiveLoudPlaybackConfirmation(
        commandSource: PlaybackCommandSource,
        bypassWarning: Boolean,
        continuePlayback: () -> Unit
    ): Boolean = PlayerManager.requestUsbExclusiveLoudPlaybackConfirmation(
        commandSource, bypassWarning, continuePlayback
    )
}
