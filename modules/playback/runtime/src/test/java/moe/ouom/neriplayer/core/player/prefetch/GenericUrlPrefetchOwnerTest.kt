package moe.ouom.neriplayer.core.player.prefetch

import androidx.media3.common.Player
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.runtime.prefetch.GenericUrlPrefetchCache
import moe.ouom.neriplayer.core.player.url.OFFLINE_CACHE_URL_PREFIX
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubeMusicMediaUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GenericUrlPrefetchOwnerTest {
    private val cache = GenericUrlPrefetchCache()
    private val cachePort = FakePrefetchCachePort()
    private val demand = PlaybackDemandTracker()

    private fun TestScope.fixture(): Pair<GenericUrlPrefetchOwner, FakeGenericUrlPrefetchPort> {
        val port = FakeGenericUrlPrefetchPort(this).apply { playlist = QUEUE }
        val owner = GenericUrlPrefetchOwner(
            port = port,
            cachePort = cachePort,
            media = PlayerCacheMediaPrefetcher(cachePort, demand),
            serverPrefetch = ServerMediaPrefetcher(FakeServerMediaPrefetchPort(), cachePort, demand),
            demand = demand,
            clock = { NOW_MS },
            cache = cache
        )
        return owner to port
    }

    @Test
    fun `the next sequential track is resolved once and handed over`() = runTest {
        val (owner, port) = fixture()
        port.resolve = { song -> SongUrlResult.Success(url = "https://cdn.test/${song.id}.mp3") }

        owner.prefetchNextTrack()
        assertEquals("key-2", owner.inFlightKey)
        runCurrent()

        assertEquals(listOf(QUEUE[1]), port.resolvedSongs)
        assertNull("finished prefetch frees the slot", owner.inFlightJob)
        assertNull(owner.inFlightKey)
        assertEquals("https://cdn.test/2.mp3", owner.consume("key-2", QUEUE[1])?.url)
        assertNull("a prefetched url is handed over only once", owner.consume("key-2", QUEUE[1]))
    }

    @Test
    fun `repeat all wraps to the first track and an uninitialized app does nothing`() = runTest {
        val (owner, port) = fixture()
        port.index = QUEUE.lastIndex

        port.applicationInitialized = false
        owner.prefetchNextTrack()
        assertNull(owner.inFlightKey)

        port.applicationInitialized = true
        owner.prefetchNextTrack()
        assertNull("no next track without repeat all", owner.inFlightKey)

        port.repeat = Player.REPEAT_MODE_ALL
        owner.prefetchNextTrack()
        assertEquals("key-1", owner.inFlightKey)
        owner.cancel("test_done")
    }

    @Test
    fun `shuffle and repeat one cancel the running prefetch`() = runTest {
        val (owner, port) = fixture()
        val running = Job()
        owner.adoptInFlightForTest(running, "key-2")

        port.shuffleEnabled = true
        owner.prefetchNextTrack()

        assertTrue(running.isCancelled)
        assertNull(owner.inFlightKey)

        val again = Job()
        owner.adoptInFlightForTest(again, "key-2")
        port.shuffleEnabled = false
        port.repeat = Player.REPEAT_MODE_ONE
        owner.prefetchNextTrack()

        assertTrue(again.isCancelled)
        assertTrue(port.resolvedSongs.isEmpty())
    }

    @Test
    fun `local youtube and direct next tracks are not prefetched`() = runTest {
        val (owner, port) = fixture()
        val unsupported = listOf(
            QUEUE[1].copy(mediaUri = "content://media/1"),
            QUEUE[1].copy(mediaUri = buildYouTubeMusicMediaUri("video")),
            QUEUE[1].copy(streamUrl = "https://direct.test/song.mp3")
        )
        unsupported.forEach { next ->
            val running = Job()
            owner.adoptInFlightForTest(running, "key-2")
            port.playlist = listOf(QUEUE[0], next)

            owner.prefetchNextTrack()

            assertTrue("prefetch for ${next.mediaUri ?: next.streamUrl} must be cancelled", running.isCancelled)
            assertNull(owner.inFlightKey)
        }
        assertTrue(port.resolvedSongs.isEmpty())
    }

    @Test
    fun `failures and offline cache urls are not stored`() = runTest {
        val (owner, port) = fixture()

        owner.prefetchNextTrack()
        runCurrent()
        assertNull(owner.consume("key-2", QUEUE[1]))

        port.resolve = { SongUrlResult.Success(url = "${OFFLINE_CACHE_URL_PREFIX}key-2") }
        owner.prefetchNextTrack()
        runCurrent()

        assertEquals(2, port.resolvedSongs.size)
        assertNull(owner.consume("key-2", QUEUE[1]))
    }

    @Test
    fun `a fresh cached url or the same in flight key is not resolved again`() = runTest {
        val (owner, port) = fixture()
        val gate = CompletableDeferred<SongUrlResult>()
        port.resolve = { gate.await() }

        owner.prefetchNextTrack()
        runCurrent()
        val first = owner.inFlightJob
        owner.prefetchNextTrack()
        runCurrent()

        assertSame(first, owner.inFlightJob)
        assertEquals(1, port.resolvedSongs.size)
        gate.complete(SongUrlResult.Success(url = "https://cdn.test/2.mp3"))
        runCurrent()

        owner.prefetchNextTrack()
        assertNull("fresh cache entry needs no new resolve", owner.inFlightJob)
        assertEquals(1, port.resolvedSongs.size)
    }

    @Test
    fun `playback keeps a reusable prefetch and cancels any other`() = runTest {
        val (owner, _) = fixture()
        val running = Job()
        owner.adoptInFlightForTest(running, "key-2")

        owner.cancelUnlessReusableFor(QUEUE[1], "play")
        assertSame(running, owner.inFlightJob)

        owner.cancelUnlessReusableFor(QUEUE[2], "play")
        assertTrue(running.isCancelled)
        assertNull(owner.inFlightJob)
        assertNull(owner.inFlightKey)

        val serverPrefetch = Job()
        owner.adoptInFlightForTest(serverPrefetch, "key-7")
        owner.cancelUnlessReusableFor(SERVER_SONG, "play")
        assertTrue("server playback never waits for the speculative writer", serverPrefetch.isCancelled)
    }

    @Test
    fun `a server next track without a usable cache only cancels the previous prefetch`() = runTest {
        val (owner, port) = fixture()
        val running = Job()
        owner.adoptInFlightForTest(running, "key-2")
        port.playlist = listOf(QUEUE[0], SERVER_SONG)

        owner.prefetchNextTrack()

        assertTrue(running.isCancelled)
        assertNull(owner.inFlightJob)
        assertNull(owner.inFlightKey)
        assertTrue(port.resolvedSongs.isEmpty())
    }

    @Test
    fun `server songs never consume a prefetched url`() = runTest {
        val (owner, _) = fixture()
        cache.put("key-7", SongUrlResult.Success(url = "https://server.test/7"), NOW_MS)

        assertNull(owner.consume("key-7", SERVER_SONG))
    }

    @Test
    fun `release cancels the running prefetch and drops cached urls`() = runTest {
        val (owner, _) = fixture()
        val running = Job()
        owner.adoptInFlightForTest(running, "key-2")
        cache.put("key-3", SongUrlResult.Success(url = "https://cdn.test/3.mp3"), NOW_MS)

        owner.release()

        assertTrue(running.isCancelled)
        assertNull(owner.inFlightJob)
        assertNull(owner.inFlightKey)
        assertFalse(cache.containsFresh("key-3", NOW_MS))
    }

    @Test
    fun `local fallback results are revalidated before hand over`() = runTest {
        val (owner, port) = fixture()
        val stale = SongUrlResult.Success(url = LOCAL_URI, isNeteaseLocalFallback = true)
        val revalidated = SongUrlResult.Success(url = LOCAL_URI, isNeteaseLocalFallback = true, durationMs = 1L)
        port.localFallback = { revalidated }

        cache.put("key-2", stale, NOW_MS)
        assertNull("disabled fallback drops the result", owner.consume("key-2", QUEUE[1]))

        port.localFallbackEnabled = true
        cache.put("key-2", stale, NOW_MS)
        assertNull("unreadable file drops the result", owner.consume("key-2", QUEUE[1]))

        port.readableLocalUris = setOf(LOCAL_URI)
        cache.put("key-2", stale, NOW_MS)
        assertSame(revalidated, owner.consume("key-2", QUEUE[1]))
    }

    private companion object {
        const val NOW_MS = 1_000_000L
        const val LOCAL_URI = "content://media/external/audio/media/2"
        val QUEUE = (1..3).map { id ->
            SongItem(
                id = id.toLong(),
                name = "Song $id",
                artist = "Artist",
                album = "Album",
                albumId = 0L,
                durationMs = 180_000L,
                coverUrl = null
            )
        }
        val SERVER_SONG = SongItem(
            id = 7L,
            name = "Server song",
            artist = "Artist",
            album = "Album",
            albumId = 0L,
            durationMs = 180_000L,
            coverUrl = null,
            channelId = ServerSongRef.CHANNEL
        )
    }
}
