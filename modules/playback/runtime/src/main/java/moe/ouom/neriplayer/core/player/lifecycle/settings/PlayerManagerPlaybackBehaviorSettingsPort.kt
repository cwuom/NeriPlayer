package moe.ouom.neriplayer.core.player.lifecycle.settings

import moe.ouom.neriplayer.core.player.PlayerManager

internal object PlayerManagerPlaybackBehaviorSettingsPort : PlaybackBehaviorSettingsPort {
    override suspend fun persistState() = PlayerManager.statePersistence.persistStateImpl()
}
