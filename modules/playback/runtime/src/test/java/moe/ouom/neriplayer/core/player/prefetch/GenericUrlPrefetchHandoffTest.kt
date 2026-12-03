package moe.ouom.neriplayer.core.player.prefetch

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.runtime.prefetch.GENERIC_URL_PREFETCH_TTL_MS
import moe.ouom.neriplayer.core.player.runtime.prefetch.GenericUrlPrefetchCache
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GenericUrlPrefetchHandoffTest {

    private val cache = GenericUrlPrefetchCache()

    private fun CoroutineScope.owner(): GenericUrlPrefetchOwner {
        val demand = PlaybackDemandTracker()
        val cachePort = FakePrefetchCachePort()
        return GenericUrlPrefetchOwner(
            port = FakeGenericUrlPrefetchPort(this),
            cachePort = cachePort,
            media = PlayerCacheMediaPrefetcher(cachePort, demand),
            serverPrefetch = ServerMediaPrefetcher(FakeServerMediaPrefetchPort(), cachePort, demand),
            demand = demand,
            clock = { NOW_MS },
            cache = cache
        )
    }

    @Test
    fun `fresh prefetched url is handed over exactly once`() = runTest {
        val owner = owner()
        cache.put(KEY, RESULT, NOW_MS)

        assertSame(RESULT, owner.consume(KEY, SONG))
        assertNull(owner.consume(KEY, SONG))
    }

    @Test
    fun `expired prefetched url is dropped instead of handed over`() = runTest {
        val owner = owner()
        cache.put(KEY, RESULT, NOW_MS - GENERIC_URL_PREFETCH_TTL_MS)

        assertNull(owner.consume(KEY, SONG))
    }

    @Test
    fun `in flight prefetch for the same key is awaited before handing over`() = runTest {
        val owner = owner()
        val inFlight = launch { cache.put(KEY, RESULT, NOW_MS) }
        owner.adoptInFlightForTest(inFlight, KEY)

        assertSame(RESULT, owner.consume(KEY, SONG))
        assertTrue(inFlight.isCompleted)
    }

    @Test
    fun `in flight prefetch that stores nothing yields no handover`() = runTest {
        val owner = owner()
        val inFlight = launch { }
        owner.adoptInFlightForTest(inFlight, KEY)

        assertNull(owner.consume(KEY, SONG))
        assertTrue(inFlight.isCompleted)
    }

    @Test
    fun `prefetch for another key or a finished job is not awaited`() = runTest {
        val owner = owner()
        val otherTrack = Job()
        owner.adoptInFlightForTest(otherTrack, "other-key")

        assertNull(owner.consume(KEY, SONG))
        assertTrue(otherTrack.isActive)
        otherTrack.cancel()

        owner.adoptInFlightForTest(Job().apply { complete() }, KEY)

        assertNull(owner.consume(KEY, SONG))
    }

    @Test
    fun `cancelling an active prefetch cancels its job and forgets the key`() = runTest {
        val owner = owner()
        val active = Job()
        owner.adoptInFlightForTest(active, KEY)

        owner.cancel("queue_changed")

        assertTrue(active.isCancelled)
        assertNull(owner.inFlightJob)
        assertNull(owner.inFlightKey)
    }

    @Test
    fun `cancelling a finished or missing prefetch only clears the bookkeeping`() = runTest {
        val owner = owner()
        val finished = Job().apply { complete() }
        owner.adoptInFlightForTest(finished, KEY)

        owner.cancel("stop")

        assertFalse(finished.isCancelled)
        assertNull(owner.inFlightJob)
        assertNull(owner.inFlightKey)

        owner.adoptInFlightForTest(null, "orphan-key")

        owner.cancel("stop")

        assertNull(owner.inFlightJob)
        assertNull(owner.inFlightKey)
    }

    private companion object {
        const val NOW_MS = 500_000L
        const val KEY = "netease-42-exhigh"
        val RESULT = SongUrlResult.Success(url = "https://m801.music.126.net/42.mp3")
        val SONG = SongItem(
            id = 42L,
            name = "Song 42",
            artist = "Artist",
            album = "Album",
            albumId = 0L,
            durationMs = 180_000L,
            coverUrl = null
        )
    }
}
