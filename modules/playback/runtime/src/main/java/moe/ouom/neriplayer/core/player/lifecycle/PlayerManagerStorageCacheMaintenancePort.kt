package moe.ouom.neriplayer.core.player.lifecycle

import moe.ouom.neriplayer.core.player.PlayerManager

internal object PlayerManagerStorageCacheMaintenancePort : StorageCacheMaintenancePort {
    override fun currentPlaybackCacheKeyForRecovery(): String? = PlayerManager.currentPlaybackCacheKeyForRecovery()
}
