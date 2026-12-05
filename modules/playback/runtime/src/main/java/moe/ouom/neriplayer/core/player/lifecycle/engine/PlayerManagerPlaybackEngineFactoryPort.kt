package moe.ouom.neriplayer.core.player.lifecycle.engine

import moe.ouom.neriplayer.core.player.PlayerManager

internal object PlayerManagerPlaybackEngineFactoryPort : PlaybackEngineFactoryPort {
    override fun createPlaybackPlayerListener(): PlaybackPlayerListener =
        PlayerManager.createPlaybackPlayerListener()
}
