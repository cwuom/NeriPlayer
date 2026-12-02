@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.prefetch

import androidx.media3.datasource.cache.Cache
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.engine.datasource.ConditionalHttpDataSourceFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions

class PlayerCacheMediaPrefetcherTest {
    private val cachePort = FakePrefetchCachePort().apply { cacheSize = 64L * 1024 * 1024 }
    private val demand = PlaybackDemandTracker()
    private val prefetcher = PlayerCacheMediaPrefetcher(cachePort, demand)
    private val cache = mock(Cache::class.java)
    private val upstream = mock(ConditionalHttpDataSourceFactory::class.java)

    @Test
    fun `a disabled or unwritable cache is never read or written`() = runTest {
        cachePort.cacheInstance = cache
        cachePort.upstream = upstream

        cachePort.cacheSize = 0L
        assertEquals("disabled media cache", 0L, prefetcher.prefetchIntoPlayerCache(URL, KEY, TARGET_BYTES))

        cachePort.cacheSize = 64L * 1024 * 1024
        cachePort.writable = false
        assertEquals("cache owner refuses writes", 0L, prefetcher.prefetchIntoPlayerCache(URL, KEY, TARGET_BYTES))

        verifyNoInteractions(cache, upstream)
    }

    @Test
    fun `a missing cache or upstream skips the network`() = runTest {
        assertEquals("cache released", 0L, prefetcher.prefetchIntoPlayerCache(URL, KEY, TARGET_BYTES))

        cachePort.cacheInstance = cache
        assertEquals("no upstream factory", 0L, prefetcher.prefetchIntoPlayerCache(URL, KEY, TARGET_BYTES))

        verifyNoInteractions(cache)
    }

    @Test
    fun `playback demand on the key wins over the media prefetch`() = runTest {
        cachePort.cacheInstance = cache
        cachePort.upstream = upstream
        demand.replace(KEY, "play")

        assertEquals(0L, prefetcher.prefetchIntoPlayerCache(URL, KEY, TARGET_BYTES))

        verifyNoInteractions(cache, upstream)
    }

    private companion object {
        const val URL = "https://cdn.test/audio.mp3"
        const val KEY = "media-prefetch-key"
        const val TARGET_BYTES = 262_144L
    }
}
