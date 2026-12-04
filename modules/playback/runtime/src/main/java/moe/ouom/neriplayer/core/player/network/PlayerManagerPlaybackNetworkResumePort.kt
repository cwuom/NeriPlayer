@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.network

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.playback.pauseImpl
import moe.ouom.neriplayer.core.player.playback.playImpl
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent

internal object PlayerManagerPlaybackNetworkResumePort : PlaybackNetworkResumePort {
    override fun isLocalSong(song: SongItem): Boolean =
        PlayerManager.isLocalSong(song)

    override fun pauseImpl(forcePersist: Boolean, commandSource: PlaybackCommandSource, allowFadeOut: Boolean, debugReason: String, flushPlayerOutput: Boolean) =
        PlayerManager.pauseImpl(forcePersist, commandSource, allowFadeOut, debugReason = debugReason, flushPlayerOutput = flushPlayerOutput)

    override fun playImpl(commandSource: PlaybackCommandSource, allowFadeIn: Boolean, resumePositionOverrideMs: Long?) =
        PlayerManager.playImpl(commandSource, allowFadeIn = allowFadeIn, resumePositionOverrideMs = resumePositionOverrideMs)

    override fun postPlayerEvent(event: PlayerEvent) =
        PlayerManager.postPlayerEvent(event)

    override fun getLocalizedString(resId: Int, vararg formatArgs: Any): String =
        PlayerManager.getLocalizedString(resId, *formatArgs)

    override fun isLocalRoomControlRestricted(): Boolean =
        PlayerManager.isLocalRoomControlRestricted()
}
