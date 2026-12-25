package moe.ouom.neriplayer.core.player.lifecycle.engine

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.hold.StorageVolumeEvent

internal object PlayerManagerPlaybackEngineFactoryPort : PlaybackEngineFactoryPort {
    override fun createPlaybackPlayerListener(): PlaybackPlayerListener =
        PlayerManager.createPlaybackPlayerListener()

    override fun onStorageVolumeEvent(event: StorageVolumeEvent) = PlayerManager.sourceHold.onStorageVolumeEvent(event)
}
