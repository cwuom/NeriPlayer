@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.hold

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.PlayerEvent

internal object PlayerManagerHeldPlaybackPort : HeldPlaybackPort {
    override fun pauseImpl(forcePersist: Boolean, commandSource: PlaybackCommandSource, allowFadeOut: Boolean, debugReason: String, flushPlayerOutput: Boolean) =
        PlayerManager.playbackTransport.pauseImpl(forcePersist, commandSource, allowFadeOut, debugReason = debugReason, flushPlayerOutput = flushPlayerOutput)

    override fun playImpl(commandSource: PlaybackCommandSource, resumePositionOverrideMs: Long?) =
        PlayerManager.playbackTransport.playImpl(commandSource, resumePositionOverrideMs = resumePositionOverrideMs)

    override fun postPlayerEvent(event: PlayerEvent) = PlayerManager.postPlayerEvent(event)

    override fun getLocalizedString(resId: Int): String = PlayerManager.getLocalizedString(resId)

    override fun isLocalRoomControlRestricted(): Boolean = PlayerManager.isLocalRoomControlRestricted()

    override fun isRoomAudioActive(): Boolean = LanPlaybackBinding.externalAudio
}
