@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.prefetch

import androidx.core.net.toUri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.engine.datasource.CacheReadTrafficDataSource
import moe.ouom.neriplayer.core.player.engine.datasource.ConditionalHttpDataSourceFactory
import moe.ouom.neriplayer.core.player.engine.datasource.SpaceAwareCacheDataSink
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.lifecycle.shouldUsePlaybackMediaCache
import moe.ouom.neriplayer.core.player.url.CachePrefetchReadiness
import moe.ouom.neriplayer.core.player.url.CachedPlaybackDescriptorSynchronizationResult
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo

private const val MEDIA_PREFETCH_MIN_BYTES = 256L * 1024L

/** 预取用到的播放缓存句柄和缓存校验；每次现读，缓存会随初始化、释放和存储设置重建 */
internal interface PrefetchCachePort {
    fun cache(): Cache?
    fun currentCacheSize(): Long

    /** 缓存所有者尚未建立时按可写处理 */
    fun canWriteCache(): Boolean
    fun upstreamFactory(): ConditionalHttpDataSourceFactory?
    fun hasCompleteCache(cacheKey: String): Boolean
    suspend fun prepareForPrefetch(
        cacheKey: String,
        shouldApplyMutation: () -> Boolean
    ): CachePrefetchReadiness
    suspend fun synchronizeDescriptor(
        cacheKey: String,
        audioInfo: PlaybackAudioInfo?,
        expectedContentLength: Long?,
        representationIdentity: String?,
        ownerSong: SongItem?,
        shouldApplyMutation: () -> Boolean
    ): CachedPlaybackDescriptorSynchronizationResult
}

/** 把媒体开头若干字节写进播放缓存，起播或预取命中同键时随时让路 */
internal class PlayerCacheMediaPrefetcher(
    private val cachePort: PrefetchCachePort,
    private val demand: PlaybackDemandTracker
) {
    suspend fun prefetchIntoPlayerCache(
        url: String,
        cacheKey: String,
        targetBytes: Long
    ): Long = withContext(Dispatchers.IO) {
        if (!shouldUsePlaybackMediaCache(cachePort.currentCacheSize()) || !cachePort.canWriteCache()) {
            return@withContext 0L
        }
        val mediaCache = cachePort.cache() ?: return@withContext 0L
        val upstreamFactory = cachePort.upstreamFactory() ?: return@withContext 0L
        val requestedBytes = targetBytes.coerceAtLeast(MEDIA_PREFETCH_MIN_BYTES)
        if (demand.shouldYieldPrefetch(cacheKey)) {
            return@withContext 0L
        }
        val calls = PrefetchCallFactory(PlayerDependencies.repositories.sharedOkHttpClient)
        try {
            val cacheDataSource = CacheDataSource.Factory()
                .setCache(mediaCache)
                .setUpstreamDataSourceFactory(upstreamFactory.forMediaPrefetch(calls))
                .setCacheReadDataSourceFactory(
                    CacheReadTrafficDataSource.Factory(PlayerDependencies.repositories.trafficStatsRepo)
                )
                .setCacheWriteDataSinkFactory(
                    SpaceAwareCacheDataSink.Factory(CacheDataSink.Factory().setCache(mediaCache)) {
                        cachePort.canWriteCache()
                    }
                )
                // 复用已有写入者的结果，等待由专属 worker 中断，避免绕过缓存重复下载
                .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE)
                .createDataSource()
            val dataSpec = DataSpec.Builder()
                .setUri(url.toUri())
                .setKey(cacheKey)
                .setPosition(0L)
                .setLength(requestedBytes)
                .build()
            readServerPrefetch(cacheDataSource, dataSpec, requestedBytes, calls) {
                shouldUsePlaybackMediaCache(cachePort.currentCacheSize()) &&
                    cachePort.canWriteCache() &&
                    !demand.shouldYieldPrefetch(cacheKey)
            }
        } finally {
            calls.cancel()
        }
    }
}
