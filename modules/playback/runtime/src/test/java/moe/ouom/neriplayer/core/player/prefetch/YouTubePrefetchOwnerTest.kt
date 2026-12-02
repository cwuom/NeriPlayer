package moe.ouom.neriplayer.core.player.prefetch

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.url.CachePrefetchReadiness
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableAudio
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableStreamType
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubeMusicMediaUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class YouTubePrefetchOwnerTest {
    private val cachePort = FakePrefetchCachePort()
    private val demand = PlaybackDemandTracker()

    private fun TestScope.fixture(): Pair<YouTubePrefetchOwner, FakeYouTubePrefetchPort> {
        val port = FakeYouTubePrefetchPort(this)
        val owner = YouTubePrefetchOwner(port, cachePort, PlayerCacheMediaPrefetcher(cachePort, demand), demand)
        return owner to port
    }

    @Test
    fun `disabled youtube or an uninitialized app does no work`() = runTest {
        val (owner, port) = fixture()
        port.enabled = false
        owner.prefetchQueueWindow(PLAYLIST, 0, "queue")
        owner.prefetchPlayableUrlWindow(PLAYLIST, 0, "visible")
        owner.kickoffPlaybackIntentWarmup(PLAYLIST.first(), "play")

        port.enabled = true
        port.applicationInitialized = false
        owner.prefetchQueueWindow(PLAYLIST, 0, "queue")

        assertTrue(port.bootstrapWarmups.isEmpty())
        assertTrue(port.kickedOff.isEmpty())
        assertNull(owner.windowJob)
    }

    @Test
    fun `queue window resolves the first two songs and clears itself when finished`() = runTest {
        val (owner, port) = fixture()
        cachePort.readiness = CachePrefetchReadiness.COMPLETE

        owner.prefetchQueueWindow(PLAYLIST, 0, "queue")

        assertEquals(1, port.bootstrapWarmups.size)
        assertEquals(listOf("v0" to "high", "v1" to "high"), port.kickedOff)
        assertEquals(setOf("v0", "v1"), owner.windowVideoIds)
        assertNotNull(owner.windowJob)

        runCurrent()

        assertEquals(listOf("yt-v0-high", "yt-v1-high"), cachePort.preparedKeys.sorted())
        assertTrue("complete cache needs no resolve: ${port.resolvedVideoIds}", port.resolvedVideoIds.isEmpty())
        assertNull(owner.windowJob)
        assertTrue(owner.windowVideoIds.isEmpty())
    }

    @Test
    fun `a new queue window cancels the previous one`() = runTest {
        val (owner, _) = fixture()
        owner.prefetchQueueWindow(PLAYLIST, 0, "first")
        val first = requireNotNull(owner.windowJob)

        owner.prefetchQueueWindow(PLAYLIST, 1, "second")

        assertTrue(first.isCancelled)
        assertEquals(setOf("v1", "v2"), owner.windowVideoIds)
        owner.cancelQueueWindow()
        assertNull(owner.windowJob)
        assertTrue(owner.windowVideoIds.isEmpty())
    }

    @Test
    fun `playable url window only kicks off the current song`() = runTest {
        val (owner, port) = fixture()

        owner.prefetchPlayableUrlWindow(PLAYLIST, 1, "visible")

        assertEquals(listOf("v1" to "high"), port.kickedOff)
        assertNull("url only warmup does not start a media window", owner.windowJob)
    }

    @Test
    fun `playback intent warmup skips non youtube songs and complete caches`() = runTest {
        val (owner, port) = fixture()

        owner.kickoffPlaybackIntentWarmup(OTHER_SONG, "play")
        cachePort.completeKeys += "yt-v0-high"
        owner.kickoffPlaybackIntentWarmup(PLAYLIST[0], "play")
        owner.kickoffPlaybackIntentWarmup(PLAYLIST[1], "play")

        assertEquals(listOf("v1" to "high"), port.kickedOff)
    }

    @Test
    fun `playback demand cancels pending resolves and the window`() = runTest {
        val (owner, port) = fixture()
        val window = Job()
        owner.adoptWindowForTest(window, setOf("v0", "v1"))

        owner.cancelForPlaybackDemand(PLAYLIST[1], "play")
        owner.cancelForPlaybackDemand(OTHER_SONG, "play")

        assertEquals(listOf("v1", null), port.cancelledResolves)
        assertTrue(window.isCancelled)
        assertNull(owner.windowJob)
        assertTrue(owner.windowVideoIds.isEmpty())
    }

    @Test
    fun `a running window is kept only for a song inside it`() = runTest {
        val (owner, _) = fixture()
        val window = Job()
        owner.adoptWindowForTest(window, setOf("v0", "v1"))

        owner.cancelUnlessReusableFor(PLAYLIST[1], "play")
        assertSame(window, owner.windowJob)

        owner.cancelUnlessReusableFor(PLAYLIST[2], "play")
        assertTrue(window.isCancelled)
        assertNull(owner.windowJob)

        val another = Job()
        owner.adoptWindowForTest(another, setOf("v0"))
        owner.cancelUnlessReusableFor(OTHER_SONG, "play")
        assertTrue(another.isCancelled)
        assertTrue(owner.windowVideoIds.isEmpty())
    }

    @Test
    fun `active playback demand on the cache key stops the media prefetch before touching the cache`() = runTest {
        val (owner, port) = fixture()
        demand.replace("yt-v0-high", "play")

        owner.prefetchQueueWindow(PLAYLIST.take(1), 0, "queue")
        runCurrent()

        assertTrue(cachePort.preparedKeys.isEmpty())
        assertTrue(port.resolvedVideoIds.isEmpty())
    }

    @Test
    fun `only direct streams are synchronized before the media prefetch`() = runTest {
        val (owner, port) = fixture()
        port.resolve = { videoId ->
            val type = if (videoId == "v0") YouTubePlayableStreamType.HLS else YouTubePlayableStreamType.DIRECT
            YouTubePlayableAudio(url = "https://rr.googlevideo.test/$videoId", contentLength = 4_096L, streamType = type)
        }

        owner.prefetchQueueWindow(PLAYLIST, 0, "queue")
        runCurrent()

        assertEquals(listOf("v0", "v1"), port.resolvedVideoIds.sorted())
        assertEquals(listOf("yt-v1-high"), cachePort.synchronizedKeys)
        assertEquals(
            "direct stream prepares the cache again after resolving",
            2,
            cachePort.preparedKeys.count { it == "yt-v1-high" }
        )
    }

    private companion object {
        val PLAYLIST = (0..2).map { index ->
            SongItem(
                id = index + 1L,
                name = "Track $index",
                artist = "Artist",
                album = "YouTube Music",
                albumId = 0L,
                durationMs = 240_000L,
                coverUrl = null,
                mediaUri = buildYouTubeMusicMediaUri("v$index")
            )
        }
        val OTHER_SONG = SongItem(
            id = 99L,
            name = "Other",
            artist = "Artist",
            album = "Album",
            albumId = 0L,
            durationMs = 200_000L,
            coverUrl = null
        )
    }
}
