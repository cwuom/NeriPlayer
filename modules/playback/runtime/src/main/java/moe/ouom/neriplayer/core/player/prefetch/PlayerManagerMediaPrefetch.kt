@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.prefetch

import androidx.core.net.toUri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.PlayerManager

private const val MEDIA_PREFETCH_MIN_BYTES = 256L * 1024L

internal suspend fun PlayerManager.prefetchIntoPlayerCache(
    url: String,
    cacheKey: String,
    targetBytes: Long
): Long = withContext(Dispatchers.IO) {
    val mediaCache = cache ?: return@withContext 0L
    val upstreamFactory = conditionalHttpFactory ?: return@withContext 0L
    val requestedBytes = targetBytes.coerceAtLeast(MEDIA_PREFETCH_MIN_BYTES)
    if (playbackDemandArbiter.shouldYieldPrefetch(cacheKey)) {
        return@withContext 0L
    }
    val calls = PrefetchCallFactory(PlayerDependencies.repositories.sharedOkHttpClient)
    try {
        val cacheDataSource = CacheDataSource.Factory()
            .setCache(mediaCache)
            .setUpstreamDataSourceFactory(upstreamFactory.forMediaPrefetch(calls))
            // 复用已有写入者的结果，等待由专属 worker 中断，避免绕过缓存重复下载
            .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE)
            .setEventListener(object : CacheDataSource.EventListener {
                override fun onCachedBytesRead(cacheSizeBytes: Long, cachedBytesRead: Long) {
                    PlayerDependencies.repositories.trafficStatsRepo.recordCacheHitBytes(cachedBytesRead)
                }

                override fun onCacheIgnored(reason: Int) = Unit
            })
            .createDataSource()
        val dataSpec = DataSpec.Builder()
            .setUri(url.toUri())
            .setKey(cacheKey)
            .setPosition(0L)
            .setLength(requestedBytes)
            .build()
        readServerPrefetch(cacheDataSource, dataSpec, requestedBytes, calls) {
            !playbackDemandArbiter.shouldYieldPrefetch(cacheKey)
        }
    } finally {
        calls.cancel()
    }
}
