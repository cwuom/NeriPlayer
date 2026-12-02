@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.prefetch

import androidx.media3.datasource.cache.Cache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock

@OptIn(ExperimentalCoroutinesApi::class)
class ServerMediaPrefetcherTest {
    private val cachePort = FakePrefetchCachePort()
    private val port = FakeServerMediaPrefetchPort()
    private val prefetcher = ServerMediaPrefetcher(port, cachePort, PlaybackDemandTracker())

    @Test
    fun `no task is prepared without an enabled cache or a server repository`() {
        assertNull("missing cache", prefetcher.prepare(SONG))

        cachePort.cacheInstance = mock(Cache::class.java)
        assertNull("cache size zero disables the media cache", prefetcher.prepare(SONG))

        cachePort.cacheSize = 64L * 1024 * 1024
        assertNull("no server repository", prefetcher.prepare(SONG))
    }

    @Test
    fun `prefetch cannot start before the player exists`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            assertFalse(prefetcher.canStartServerPrefetch(REF.cacheKey))
        } finally {
            Dispatchers.resetMain()
        }
    }

    private companion object {
        val REF = ServerSongRef("00000000-0000-0000-0000-000000000001", "song-1")
        val SONG = SongItem(
            1L, "Server song", "Artist", "Album", 0L, 180_000L, null,
            channelId = ServerSongRef.CHANNEL, audioId = REF.audioId, mediaUri = REF.mediaUri
        )
    }
}
