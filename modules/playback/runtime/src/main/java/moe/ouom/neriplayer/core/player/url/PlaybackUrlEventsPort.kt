package moe.ouom.neriplayer.core.player.url

import moe.ouom.neriplayer.data.model.playback.PlayerEvent

internal interface PlaybackUrlEventsPort {
    fun getLocalizedString(resId: Int, vararg args: Any): String
    fun postPlayerEvent(event: PlayerEvent)
}
