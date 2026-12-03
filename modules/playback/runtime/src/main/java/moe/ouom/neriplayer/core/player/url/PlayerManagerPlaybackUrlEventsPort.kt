package moe.ouom.neriplayer.core.player.url

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.playback.PlayerEvent

internal object PlayerManagerPlaybackUrlEventsPort : PlaybackUrlEventsPort {
    override fun getLocalizedString(resId: Int, vararg args: Any): String =
        PlayerManager.getLocalizedString(resId, *args)

    override fun postPlayerEvent(event: PlayerEvent) = PlayerManager.postPlayerEvent(event)
}
