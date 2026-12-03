package moe.ouom.neriplayer.core.player.lifecycle

import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.url.currentPlaybackCacheKeyForRecovery

internal object PlayerManagerStorageCacheMaintenancePort : StorageCacheMaintenancePort {
    override fun currentPlaybackCacheKeyForRecovery(): String? = PlayerManager.currentPlaybackCacheKeyForRecovery()
}
