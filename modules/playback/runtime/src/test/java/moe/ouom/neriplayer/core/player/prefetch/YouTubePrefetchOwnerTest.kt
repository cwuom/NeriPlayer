package moe.ouom.neriplayer.core.player.prefetch

import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.core.player.url.CachePrefetchReadiness
import moe.ouom.neriplayer.core.player.url.CachedPlaybackDescriptorSynchronizationResult
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableAudio
import moe.ouom.neriplayer.data.model.youtube.playback.YouTubePlayableStreamType
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubeMusicMediaUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class YouTubePrefetchOwnerTest {
    private val cachePort = FakePrefetchCachePort()
    private val demand = PlaybackDemandTracker()

    private val inIo = ThreadLocal<Boolean>()

    private fun TestScope.fixture(): Pair<YouTubePrefetchOwner, FakeYouTubePrefetchPort> {
        val port = FakeYouTubePrefetchPort(CoroutineScope(coroutineContext + inIo.asContextElement(true)))
        val owner = YouTubePrefetchOwner(
            port, cachePort, PlayerCacheMediaPrefetcher(cachePort, demand), demand, StandardTestDispatcher(testScheduler)
        )
        return owner to port
    }

    @Test
    fun `click and playback share one cancellable IO check for the same quality`() = runTest {
        val (owner, port) = fixture()
        val checks = mutableListOf<String>()
        cachePort.onCompleteCheck = {
            assertEquals(true, inIo.get())
            checks += it
        }
        cachePort.completeKeys += "yt-v0-high"
        owner.prefetchPlayableUrlWindow(PLAYLIST, 0, "click")
        owner.kickoffPlaybackIntentWarmup(PLAYLIST[0], "play")
        owner.cancelForPlaybackDemand(PLAYLIST[0], "play")
        assertTrue(checks.isEmpty())
        runCurrent()
        assertEquals(listOf("yt-v0-high"), checks)
        assertTrue(port.kickedOff.isEmpty())
        assertTrue(port.bootstrapWarmups.isEmpty())

        port.quality = "low"
        owner.kickoffPlaybackIntentWarmup(PLAYLIST[0], "play")
        runCurrent()
        assertEquals(listOf("yt-v0-high", "yt-v0-low"), checks)
        assertEquals(listOf("v0" to "low"), port.kickedOff)
    }

    @Test
    fun `changing quality or closing the window discards pending URL checks`() = runTest {
        val (owner, port) = fixture()
        val checks = mutableListOf<String>()
        cachePort.onCompleteCheck = { checks += it }
        owner.prefetchPlayableUrlWindow(PLAYLIST, 0, "click")
        port.quality = "low"
        owner.kickoffPlaybackIntentWarmup(PLAYLIST[0], "play")
        runCurrent()
        assertEquals(listOf("yt-v0-low"), checks)
        assertEquals(listOf("v0" to "low"), port.kickedOff)
        assertTrue(port.bootstrapWarmups.isEmpty())

        owner.prefetchPlayableUrlWindow(PLAYLIST, 1, "next")
        owner.cancelQueueWindow()
        runCurrent()
        assertEquals(listOf("yt-v0-low"), checks)
        assertEquals(listOf("v0" to "low"), port.kickedOff)
    }

    @Test
    fun `a track change during a cache probe cannot restart cancelled resolves`() = runTest {
        val (owner, port) = fixture()
        val checks = mutableListOf<String>()
        cachePort.onCompleteCheck = { key ->
            assertEquals(true, inIo.get())
            checks += key
            if (key == "yt-v0-high") {
                owner.kickoffPlaybackIntentWarmup(PLAYLIST[1], "next")
                owner.cancelForPlaybackDemand(PLAYLIST[1], "next")
            }
        }
        owner.prefetchPlayableUrlWindow(PLAYLIST, 0, "click")
        runCurrent()
        assertEquals(listOf("yt-v0-high", "yt-v1-high"), checks)
        assertEquals(listOf("v1" to "high"), port.kickedOff)
        assertTrue(port.bootstrapWarmups.isEmpty())

        owner.prefetchQueueWindow(PLAYLIST.take(1), 0, "queue")
        runCurrent()
        assertEquals(listOf("v1" to "high", "v1" to "high"), port.kickedOff)
        assertTrue(port.resolvedVideoIds.isEmpty())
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

        assertEquals(setOf("v0", "v1"), owner.windowVideoIds)
        assertNotNull(owner.windowJob)

        runCurrent()

        assertEquals(1, port.bootstrapWarmups.size)
        assertEquals(listOf("v0" to "high", "v1" to "high"), port.kickedOff)
        assertEquals(listOf("yt-v0-high", "yt-v1-high"), cachePort.preparedKeys.sorted())
        assertTrue("complete cache needs no resolve: ${port.resolvedVideoIds}", port.resolvedVideoIds.isEmpty())
        assertNull(owner.windowJob)
        assertTrue(owner.windowVideoIds.isEmpty())
    }

    @Test
    fun `songs already cached in full ask youtube for nothing`() = runTest {
        val (owner, port) = fixture()
        port.otherPlayableQualities = listOf("very_high")
        cachePort.completeKeys += listOf("yt-v0-high", "yt-v1-very_high")

        owner.prefetchQueueWindow(PLAYLIST, 0, "queue")
        owner.prefetchPlayableUrlWindow(PLAYLIST, 0, "visible")
        runCurrent()

        assertTrue(port.bootstrapWarmups.isEmpty())
        assertTrue(port.kickedOff.isEmpty())
        assertNull(owner.windowJob)

        cachePort.completeKeys -= "yt-v1-very_high"
        owner.prefetchQueueWindow(PLAYLIST, 0, "queue")
        runCurrent()

        assertEquals(listOf("v1" to "high"), port.kickedOff)
        owner.cancelQueueWindow()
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
        runCurrent()

        assertEquals(listOf("v1" to "high"), port.kickedOff)
        assertNull("url only warmup does not start a media window", owner.windowJob)
    }

    @Test
    fun `playback intent warmup skips non youtube songs and complete caches`() = runTest {
        val (owner, port) = fixture()

        owner.kickoffPlaybackIntentWarmup(OTHER_SONG, "play")
        cachePort.completeKeys += "yt-v0-high"
        owner.kickoffPlaybackIntentWarmup(PLAYLIST[0], "play")
        runCurrent()
        owner.kickoffPlaybackIntentWarmup(PLAYLIST[1], "play")
        runCurrent()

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

    @Test
    fun `warmup byte budgets favour the current track and never exceed the stream`() {
        assertEquals("current track of a short window", 2_304L * 1024, resolveYouTubeWarmupPrefetchBytes(0, 2, null))
        assertEquals("next track of a short window", 1_536L * 1024, resolveYouTubeWarmupPrefetchBytes(1, 2, null))
        assertEquals("current track of a three track window", 2_048L * 1024, resolveYouTubeWarmupPrefetchBytes(0, 3, null))
        assertEquals("next track of a three track window", 1_024L * 1024, resolveYouTubeWarmupPrefetchBytes(1, 3, 0L))
        assertEquals("later tracks keep the base budget", 512L * 1024, resolveYouTubeWarmupPrefetchBytes(2, 4, -1L))
        assertEquals("a short stream caps the budget", 4_096L, resolveYouTubeWarmupPrefetchBytes(0, 1, 4_096L))
        assertEquals("a long stream keeps the budget", 2_304L * 1024, resolveYouTubeWarmupPrefetchBytes(0, 1, 50_000_000L))
    }

    @Test
    fun `playback intent warmup prefers a non blank audio id and skips tracks without any id`() = runTest {
        val (owner, port) = fixture()
        port.youTubeTrack = { true }

        owner.kickoffPlaybackIntentWarmup(PLAYLIST[0].copy(audioId = "audio-id"), "play")
        runCurrent()
        owner.kickoffPlaybackIntentWarmup(PLAYLIST[1].copy(audioId = " "), "play")
        runCurrent()
        owner.kickoffPlaybackIntentWarmup(OTHER_SONG, "play")
        runCurrent()

        assertEquals(listOf("audio-id" to "high", "v1" to "high"), port.kickedOff)
    }

    @Test
    fun `a missing finished or unidentifiable window is never reused`() = runTest {
        val (owner, port) = fixture()
        owner.cancelUnlessReusableFor(PLAYLIST[0], "play")
        assertNull(owner.windowJob)

        val finished = Job().apply { complete() }
        owner.adoptWindowForTest(finished, setOf("v0"))
        owner.cancelUnlessReusableFor(PLAYLIST[0], "play")
        assertNull("a finished window is dropped", owner.windowJob)
        assertTrue(owner.windowVideoIds.isEmpty())

        port.youTubeTrack = { true }
        val running = Job()
        owner.adoptWindowForTest(running, setOf("v0"))
        owner.cancelUnlessReusableFor(OTHER_SONG, "play")
        assertTrue("a track without a video id cannot reuse the window", running.isCancelled)

        val byAudioId = Job()
        owner.adoptWindowForTest(byAudioId, setOf("audio-id"))
        owner.cancelUnlessReusableFor(OTHER_SONG.copy(audioId = "audio-id"), "play")
        assertSame("the audio id identifies the reusable track", byAudioId, owner.windowJob)
        owner.cancelQueueWindow()
    }

    @Test
    fun `playback demand without a window only cancels pending resolves`() = runTest {
        val (owner, port) = fixture()

        owner.cancelForPlaybackDemand(PLAYLIST[0], "play")

        assertEquals(listOf<String?>("v0"), port.cancelledResolves)
        assertNull(owner.windowJob)
    }

    @Test
    fun `an unresolved stream or a rejected descriptor never reaches the media prefetch`() = runTest {
        val (owner, port) = fixture()
        cachePort.synchronization = CachedPlaybackDescriptorSynchronizationResult.CACHE_UNUSABLE
        port.resolve = { videoId -> if (videoId == "v0") null else direct(videoId) }

        owner.prefetchQueueWindow(PLAYLIST, 0, "queue")
        runCurrent()

        assertEquals(listOf("v0", "v1"), port.resolvedVideoIds.sorted())
        assertEquals("only the resolved stream is synchronized", listOf("yt-v1-high"), cachePort.synchronizedKeys)
        assertEquals("a rejected descriptor is not prepared again", 1, cachePort.preparedKeys.count { it == "yt-v1-high" })
        assertEquals("nothing reached the media cache", 0, cachePort.cacheSizeReads)
    }

    @Test
    fun `playback demand after the resolve stops the media prefetch`() = runTest {
        val (owner, port) = fixture()
        port.resolve = { videoId ->
            demand.replace("yt-$videoId-high", "play")
            direct(videoId)
        }

        owner.prefetchQueueWindow(PLAYLIST.take(1), 0, "queue")
        runCurrent()

        assertEquals(listOf("yt-v0-high"), cachePort.synchronizedKeys)
        assertEquals("the cache is not prepared for a key playback owns", listOf("yt-v0-high"), cachePort.preparedKeys)
        assertEquals(0, cachePort.cacheSizeReads)
    }

    @Test
    fun `a cache completed while resolving needs no media prefetch`() = runTest {
        val (owner, port) = fixture()
        port.resolve = { videoId ->
            cachePort.readiness = CachePrefetchReadiness.COMPLETE
            direct(videoId)
        }

        owner.prefetchQueueWindow(PLAYLIST.take(1), 0, "queue")
        runCurrent()

        assertEquals(listOf("yt-v0-high", "yt-v0-high"), cachePort.preparedKeys)
        assertEquals(0, cachePort.cacheSizeReads)
    }

    @Test
    fun `a direct stream reaches the media prefetcher once every cache check passed`() = runTest {
        val (owner, port) = fixture()
        port.resolve = { videoId -> direct(videoId) }

        owner.prefetchQueueWindow(PLAYLIST.take(1), 0, "queue")
        requireNotNull(owner.windowJob).join()

        assertEquals("the media prefetcher checked the player cache", 1, cachePort.cacheSizeReads)
        assertEquals(listOf(true, true, true), cachePort.mutationGuards)
    }

    @Test
    fun `a failed resolve is contained and frees the window`() = runTest {
        val (owner, port) = fixture()
        port.resolve = { error("player API unavailable") }

        owner.prefetchQueueWindow(PLAYLIST.take(1), 0, "queue")
        val window = requireNotNull(owner.windowJob)
        runCurrent()

        assertTrue(window.isCompleted)
        assertFalse("a failed stream does not fail the window", window.isCancelled)
        assertNull(owner.windowJob)
    }

    @Test
    fun `cancelling a window while resolving stops the stream before the cache`() = runTest {
        val (owner, port) = fixture()
        val gate = CompletableDeferred<YouTubePlayableAudio?>()
        port.resolve = { gate.await() }

        owner.prefetchQueueWindow(PLAYLIST.take(1), 0, "queue")
        runCurrent()
        val window = requireNotNull(owner.windowJob)
        owner.cancelQueueWindow()
        runCurrent()

        assertTrue(window.isCancelled)
        assertTrue(window.isCompleted)
        assertEquals(listOf("v0"), port.resolvedVideoIds)
        assertTrue(cachePort.synchronizedKeys.isEmpty())
    }

    @Test
    fun `a replacement window does not wait for a stream that ignores cancellation`() = runTest {
        val (owner, port) = fixture()
        var stuck: Continuation<YouTubePlayableAudio?>? = null
        port.resolve = { _ ->
            if (stuck == null) suspendCoroutine { continuation -> stuck = continuation } else null
        }
        owner.prefetchQueueWindow(PLAYLIST.take(1), 0, "first")
        runCurrent()
        val first = requireNotNull(owner.windowJob)

        owner.prefetchQueueWindow(PLAYLIST.take(1), 0, "second")
        runCurrent()

        assertEquals("the replacement resolves without waiting", listOf("v0", "v0"), port.resolvedVideoIds)
        assertTrue(first.isCancelled)
        assertFalse("the stuck stream is still running", first.isCompleted)
        requireNotNull(stuck).resume(null)
        runCurrent()
        assertTrue(first.isCompleted)
    }

    private fun direct(videoId: String) = YouTubePlayableAudio(
        url = "https://rr.googlevideo.test/$videoId",
        contentLength = 4_096L,
        streamType = YouTubePlayableStreamType.DIRECT
    )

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
