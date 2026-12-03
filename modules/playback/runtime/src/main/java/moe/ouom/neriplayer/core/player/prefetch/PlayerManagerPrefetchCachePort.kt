@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.prefetch

import androidx.media3.datasource.cache.Cache
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.engine.datasource.ConditionalHttpDataSourceFactory
import moe.ouom.neriplayer.core.player.url.CachePrefetchReadiness
import moe.ouom.neriplayer.core.player.url.CachedPlaybackDescriptorSynchronizationResult
import moe.ouom.neriplayer.core.player.url.hasCompleteExoPlayerCache
import moe.ouom.neriplayer.core.player.url.prepareExoPlayerCacheForPrefetch
import moe.ouom.neriplayer.core.player.url.synchronizeCachedPlaybackDescriptor
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo

internal object PlayerManagerPrefetchCachePort : PrefetchCachePort {
    override fun cache(): Cache? = PlayerManager.cache

    override fun currentCacheSize(): Long = PlayerManager.currentCacheSize

    override fun canWriteCache(): Boolean = PlayerManager.playbackMediaCacheOwner?.canWriteCache != false

    override fun upstreamFactory(): ConditionalHttpDataSourceFactory? = PlayerManager.conditionalHttpFactory

    override fun hasCompleteCache(cacheKey: String): Boolean = PlayerManager.hasCompleteExoPlayerCache(cacheKey)

    override suspend fun prepareForPrefetch(
        cacheKey: String,
        shouldApplyMutation: () -> Boolean
    ): CachePrefetchReadiness = PlayerManager.prepareExoPlayerCacheForPrefetch(cacheKey, shouldApplyMutation)

    override suspend fun synchronizeDescriptor(
        cacheKey: String,
        audioInfo: PlaybackAudioInfo?,
        expectedContentLength: Long?,
        representationIdentity: String?,
        ownerSong: SongItem?,
        shouldApplyMutation: () -> Boolean
    ): CachedPlaybackDescriptorSynchronizationResult = PlayerManager.synchronizeCachedPlaybackDescriptor(
        cacheKey = cacheKey,
        audioInfo = audioInfo,
        expectedContentLength = expectedContentLength,
        representationIdentity = representationIdentity,
        ownerSong = ownerSong,
        shouldApplyMutation = shouldApplyMutation
    )
}
