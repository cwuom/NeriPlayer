package moe.ouom.neriplayer.core.player.url

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.data.model.playback.PlayerEvent

internal object PlayerManagerStoragePermissionEventsPort : StoragePermissionEventsPort {
    override fun postPlayerEvent(event: PlayerEvent) = PlayerManager.postPlayerEvent(event)
    override fun getLocalizedString(resId: Int): String = PlayerManager.getLocalizedString(resId)
}
