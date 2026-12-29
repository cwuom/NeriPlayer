package moe.ouom.neriplayer.core.player.prefetch

import androidx.media3.common.Player
import androidx.media3.datasource.cache.Cache
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.core.player.heartbeat.DislikesFixture
import moe.ouom.neriplayer.core.player.heartbeat.dislikedSong
import moe.ouom.neriplayer.core.player.runtime.prefetch.GENERIC_URL_PREFETCH_RETRY_COUNT
import moe.ouom.neriplayer.core.player.runtime.prefetch.GenericUrlPrefetchCache
import moe.ouom.neriplayer.core.player.runtime.source.SongUrlFailureKind
import moe.ouom.neriplayer.core.player.url.CachePrefetchReadiness
import moe.ouom.neriplayer.core.player.url.CachedPlaybackDescriptorSynchronizationResult
import moe.ouom.neriplayer.core.player.url.cache.OFFLINE_CACHE_URL_PREFIX
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.platform.youtube.api.transport.buildYouTubeMusicMediaUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

@OptIn(ExperimentalCoroutinesApi::class)
class GenericUrlPrefetchOwnerTest {
    private val cache = GenericUrlPrefetchCache()
    private val cachePort = FakePrefetchCachePort()
    private val demand = PlaybackDemandTracker()
    private val serverPort = FakeServerMediaPrefetchPort()

    private fun TestScope.fixture(): Pair<GenericUrlPrefetchOwner, FakeGenericUrlPrefetchPort> {
        val port = FakeGenericUrlPrefetchPort(this).apply { playlist = QUEUE }
        val owner = GenericUrlPrefetchOwner(
            port = port,
            cachePort = cachePort,
            media = PlayerCacheMediaPrefetcher(cachePort, demand),
            serverPrefetch = ServerMediaPrefetcher(serverPort, cachePort, demand),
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
        assertEquals("https://cdn.test/2.mp3", owner.consumedUrl("key-2", QUEUE[1]))
        assertNull("a prefetched url is handed over only once", owner.consume("key-2", QUEUE[1]))
    }

    @Test
    fun `a disliked song is not prefetched because playback passes over it`() = runTest {
        val (owner, port) = fixture()
        port.resolve = { song -> SongUrlResult.Success(url = "https://cdn.test/${song.id}.mp3") }

        DislikesFixture(dislikedSong(QUEUE[1])).installedDuring {
            owner.prefetchNextTrack()
            assertEquals("key-3", owner.inFlightKey)
        }
        owner.cancel("test_done")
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
    fun `shuffle prefetches the next track of the reordered queue but never wraps into a reshuffle`() = runTest {
        val (owner, port) = fixture()
        port.shuffleEnabled = true
        port.resolve = { song -> SongUrlResult.Success(url = "https://cdn.test/${song.id}.mp3") }

        owner.prefetchNextTrack()
        runCurrent()
        assertEquals("the shuffled queue is played in order", listOf(QUEUE[1]), port.resolvedSongs)

        val running = Job()
        owner.adoptInFlightForTest(running, "key-1")
        port.index = QUEUE.lastIndex
        port.repeat = Player.REPEAT_MODE_ALL
        owner.prefetchNextTrack()

        assertTrue("wrapping reshuffles, so the first track is unknown", running.isCancelled)
        assertNull(owner.inFlightKey)
        assertEquals(1, port.resolvedSongs.size)
    }

    @Test
    fun `repeat one cancels the running prefetch`() = runTest {
        val (owner, port) = fixture()
        val running = Job()
        owner.adoptInFlightForTest(running, "key-2")
        port.repeat = Player.REPEAT_MODE_ONE

        owner.prefetchNextTrack()

        assertTrue(running.isCancelled)
        assertNull(owner.inFlightKey)
        assertTrue(port.resolvedSongs.isEmpty())
    }

    @Test
    fun `a queue change retargets the prefetch only once the current track is ready`() = runTest {
        val (owner, port) = fixture()
        port.currentTrackReady = false

        owner.retargetNextTrack()
        assertNull("a starting track leaves the prefetch to its READY callback", owner.inFlightKey)

        port.currentTrackReady = true
        port.playlist = listOf(QUEUE[0], QUEUE[2], QUEUE[1])
        owner.retargetNextTrack()
        assertEquals("key-3", owner.inFlightKey)
        owner.cancel("test_done")
    }

    @Test
    fun `the prefetch resolves with a short retry budget`() = runTest {
        val (owner, port) = fixture()

        owner.prefetchNextTrack()
        runCurrent()

        assertEquals(GENERIC_URL_PREFETCH_RETRY_COUNT, port.retryBudgets.single().maxRetries)
    }

    @Test
    fun `a definitive failure is handed to the waiting playback and not prefetched again`() = runTest {
        val (owner, port) = fixture()
        val gate = CompletableDeferred<SongUrlResult>()
        port.resolve = { gate.await() }
        port.failureKind = SongUrlFailureKind.DEFINITIVE
        owner.prefetchNextTrack()
        runCurrent()

        val waiting = async { owner.consume("key-2", QUEUE[1]) }
        runCurrent()
        gate.complete(SongUrlResult.Failure)

        assertSame(SongUrlResult.Failure, waiting.await())
        owner.prefetchNextTrack()
        assertNull("a remembered refusal is not prefetched again", owner.inFlightJob)
        assertEquals(1, port.resolvedSongs.size)
        assertNull("an older refusal is not handed to playback", owner.consume("key-2", QUEUE[1]))
    }

    @Test
    fun `a refusal is not handed over once its account or alternate source policy changed`() = runTest {
        val (owner, port) = fixture()
        val launchedUnder = port.refusalPremises
        val changes = mapOf<String, (PrefetchRefusalContext) -> PrefetchRefusalContext>(
            "another account" to { it.copy(neteaseAccountKey = "account-b") },
            "signed out" to { it.copy(neteaseAccountKey = null) },
            "left the listen together room" to { it.copy(alternateSourcesDeferred = !it.alternateSourcesDeferred) },
            "local fallback toggled" to { it.copy(localFallbackEnabled = !it.localFallbackEnabled) },
            "bili auto source toggled" to { it.copy(autoBiliSourceEnabled = !it.autoBiliSourceEnabled) }
        )
        changes.forEach { (change, apply) ->
            owner.release()
            port.refusalPremises = launchedUnder
            val gate = CompletableDeferred<SongUrlResult>()
            port.resolve = { gate.await() }
            port.failureKind = SongUrlFailureKind.DEFINITIVE
            owner.prefetchNextTrack()
            runCurrent()

            val waiting = async { owner.consume("key-2", QUEUE[1]) }
            runCurrent()
            port.refusalPremises = apply(launchedUnder)
            gate.complete(SongUrlResult.Failure)

            assertNull("$change: playback resolves the song again", waiting.await())
        }
        assertEquals(changes.size, port.resolvedSongs.size)
    }

    @Test
    fun `a refusal re-checks the local fallback that a later scan may have matched`() = runTest {
        val (owner, port) = fixture()
        val local = SongUrlResult.Success(url = "content://media/external/audio/media/2")
        val lookups = mutableListOf<SongItem>()
        var scanned = false
        port.localFallback = { song -> lookups += song; local.takeIf { scanned } }
        port.refusalPremises = port.refusalPremises.copy(localFallbackEnabled = true)
        port.failureKind = SongUrlFailureKind.DEFINITIVE
        suspend fun handOver(): SongUrlResult? {
            owner.release()
            val gate = CompletableDeferred<SongUrlResult>()
            port.resolve = { gate.await() }
            owner.prefetchNextTrack()
            runCurrent()
            val waiting = async { owner.consume("key-2", QUEUE[1]) }
            runCurrent()
            gate.complete(SongUrlResult.Failure)
            return waiting.await()
        }

        assertSame("no local match yet keeps the refusal", SongUrlResult.Failure, handOver())
        scanned = true
        assertSame("a file the scan matched since then is played", local, handOver())

        port.refusalPremises = port.refusalPremises.copy(alternateSourcesDeferred = true)
        assertSame("deferred alternate sources never use the local file", SongUrlResult.Failure, handOver())
        port.refusalPremises = port.refusalPremises.copy(alternateSourcesDeferred = false, localFallbackEnabled = false)
        assertSame(SongUrlResult.Failure, handOver())
        assertEquals(listOf(QUEUE[1], QUEUE[1]), lookups)
    }

    @Test
    fun `a cached new target cancels the prefetch of the target it replaced`() = runTest {
        val (owner, port) = fixture()
        cache.put("key-2", SongUrlResult.Success(url = "https://cdn.test/2.mp3"), NOW_MS)
        val gate = CompletableDeferred<SongUrlResult>()
        port.resolve = { gate.await() }
        port.playlist = listOf(QUEUE[0], QUEUE[2], QUEUE[1])
        owner.retargetNextTrack()
        runCurrent()
        val replaced = owner.inFlightJob
        assertEquals("key-3", owner.inFlightKey)

        port.playlist = QUEUE
        owner.retargetNextTrack()

        assertTrue("the old target stops resolving and downloading", replaced!!.isCancelled)
        assertNull(owner.inFlightKey)
        assertEquals(listOf(QUEUE[2]), port.resolvedSongs)

        val sameTarget = Job()
        owner.adoptInFlightForTest(sameTarget, "key-2")
        owner.retargetNextTrack()
        assertFalse("a running prefetch of the cached target itself is kept", sameTarget.isCancelled)
        owner.cancel("test_done")
    }

    @Test
    fun `unconfirmed and transient failures are neither handed over nor remembered`() = runTest {
        val (owner, port) = fixture()
        listOf(SongUrlFailureKind.UNCONFIRMED, SongUrlFailureKind.TRANSIENT).forEach { kind ->
            val gate = CompletableDeferred<SongUrlResult>()
            port.resolve = { gate.await() }
            port.failureKind = kind
            owner.prefetchNextTrack()
            runCurrent()

            val waiting = async { owner.consume("key-2", QUEUE[1]) }
            runCurrent()
            gate.complete(SongUrlResult.Failure)

            assertNull("$kind falls back to a full resolve", waiting.await())
        }
        assertEquals("every failure is prefetched again", 2, port.resolvedSongs.size)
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
    fun `an address is kept only while its source says it works`() = runTest {
        val (owner, port) = fixture()
        port.resolve = { SongUrlResult.Success(url = "https://cdn.test/2.mp3", expiresAtMs = NOW_MS + 60_000) }
        owner.prefetchNextTrack()
        runCurrent()
        assertTrue(cache.containsFresh("key-2", NOW_MS + 59_999))
        assertFalse(cache.containsFresh("key-2", NOW_MS + 60_000))

        port.resolve = { SongUrlResult.Success(url = "https://cdn.test/2.mp3", expiresAtMs = NOW_MS - 1) }
        owner.prefetchNextTrack()
        runCurrent()
        assertFalse(cache.containsFresh("key-2", NOW_MS + 1))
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

    @Test
    fun `a readable prefetched file is discarded when it no longer matches the song`() = runTest {
        val (owner, port) = fixture()
        port.localFallbackEnabled = true
        port.readableLocalUris = setOf(LOCAL_URI)
        val matches = mutableListOf<SongItem>()
        port.localFallback = { song -> matches += song; null }
        cache.put("key-2", SongUrlResult.Success(url = LOCAL_URI, isNeteaseLocalFallback = true), NOW_MS)

        assertNull(owner.consume("key-2", QUEUE[1]))
        assertEquals(listOf(QUEUE[1]), matches)
    }

    @Test
    fun `local urls are stored without a media prefetch and other urls are dropped`() = runTest {
        val (owner, port) = fixture()
        port.resolve = { SongUrlResult.Success(url = LOCAL_URI) }
        owner.prefetchNextTrack()
        runCurrent()
        assertEquals(LOCAL_URI, owner.consumedUrl("key-2", QUEUE[1]))
        assertTrue("local files never enter the player cache", cachePort.synchronizedKeys.isEmpty())

        port.resolve = { SongUrlResult.Success(url = "http://plain.test/2.mp3") }
        owner.prefetchNextTrack()
        runCurrent()
        assertEquals(2, port.resolvedSongs.size)
        assertNull("a url that is neither direct nor local is not kept", owner.consume("key-2", QUEUE[1]))
    }

    @Test
    fun `a failing resolve frees the slot without storing a url`() = runTest {
        val (owner, port) = fixture()
        port.resolve = { error("resolver offline") }

        owner.prefetchNextTrack()
        runCurrent()

        assertNull(owner.inFlightJob)
        assertNull(owner.consume("key-2", QUEUE[1]))
    }

    @Test
    fun `cancelling a resolving prefetch cancels its job`() = runTest {
        val (owner, port) = fixture()
        port.resolve = { CompletableDeferred<SongUrlResult>().await() }
        owner.prefetchNextTrack()
        runCurrent()
        val job = requireNotNull(owner.inFlightJob)

        owner.cancel("queue_changed")
        runCurrent()

        assertTrue(job.isCancelled)
        assertTrue(job.isCompleted)
    }

    @Test
    fun `a blank cache key is rejected before anything is resolved`() = runTest {
        val (owner, port) = fixture()
        port.cacheKeyOf = { " " }

        assertThrows(AssertionError::class.java) { owner.prefetchNextTrack() }

        assertNull(owner.inFlightJob)
        assertTrue(port.resolvedSongs.isEmpty())
    }

    @Test
    fun `a finished prefetch for the same key is replaced`() = runTest {
        val (owner, port) = fixture()
        val finished = Job().apply { complete() }
        owner.adoptInFlightForTest(finished, "key-2")

        owner.prefetchNextTrack()
        assertNotSame(finished, owner.inFlightJob)
        runCurrent()

        assertEquals(listOf(QUEUE[1]), port.resolvedSongs)
    }

    @Test
    fun `playback without an active prefetch or of an unsupported track never keeps the slot`() = runTest {
        val (owner, _) = fixture()
        owner.cancelUnlessReusableFor(QUEUE[1], "play")
        assertNull(owner.inFlightJob)

        val finished = Job().apply { complete() }
        owner.adoptInFlightForTest(finished, "key-2")
        owner.cancelUnlessReusableFor(QUEUE[1], "play")
        assertSame("a finished prefetch is left to its completion handler", finished, owner.inFlightJob)

        val running = Job()
        owner.adoptInFlightForTest(running, "key-2")
        owner.cancelUnlessReusableFor(QUEUE[1].copy(mediaUri = "content://media/2"), "play")
        assertTrue("a local track never reuses a URL prefetch", running.isCancelled)
        assertNull(owner.inFlightJob)
        assertNull(owner.inFlightKey)
    }

    @Test
    fun `a direct url with audio info is synchronized and prepared before its media prefetch`() = runTest {
        val (owner, port) = fixture()
        port.resolve = { directResult() }

        owner.prefetchNextTrack()
        requireNotNull(owner.inFlightJob).join()

        assertEquals(listOf("key-2"), cachePort.synchronizedKeys)
        assertEquals(listOf("key-2"), cachePort.preparedKeys)
        assertEquals(listOf(true, true), cachePort.mutationGuards)
        assertEquals("the media prefetcher checked the player cache", 1, cachePort.cacheSizeReads)
    }

    @Test
    fun `playback demand or a rejected descriptor skips the media prefetch but keeps the url`() = runTest {
        val (owner, port) = fixture()
        port.resolve = { directResult() }
        demand.replace("key-2", "play")
        owner.prefetchNextTrack()
        requireNotNull(owner.inFlightJob).join()
        assertTrue("playback owns the media key", cachePort.synchronizedKeys.isEmpty())
        assertEquals("https://cdn.test/2.mp3", owner.consumedUrl("key-2", QUEUE[1]))

        demand.clear("played")
        cachePort.synchronization = CachedPlaybackDescriptorSynchronizationResult.SKIPPED
        owner.prefetchNextTrack()
        requireNotNull(owner.inFlightJob).join()
        assertEquals(listOf("key-2"), cachePort.synchronizedKeys)
        assertTrue("a rejected descriptor is not prepared", cachePort.preparedKeys.isEmpty())
        assertEquals(0, cachePort.cacheSizeReads)
    }

    @Test
    fun `playback waiting for the address of a preview does not wait for its download as well`() = runTest {
        val (owner, port) = fixture()
        val address = CompletableDeferred<SongUrlResult>()
        port.resolve = { address.await() }
        owner.prefetchNextTrack()
        runCurrent()
        // 地址还没拿到就切到这首歌，此时只知道歌曲原来的缓存键
        demand.replace("key-2", "play")
        val waiting = async { owner.consumedUrl("key-2", QUEUE[1]) }
        runCurrent()

        address.complete(directResult().copy(cacheKeyOverride = "key-2-preview"))

        assertEquals("https://cdn.test/2.mp3", waiting.await())
        assertTrue("the song is not downloaded ahead while playback waits", cachePort.synchronizedKeys.isEmpty())
    }

    @Test
    fun `a complete or unavailable media cache needs no media prefetch`() = runTest {
        val (owner, port) = fixture()
        port.resolve = { directResult() }

        listOf(CachePrefetchReadiness.COMPLETE, CachePrefetchReadiness.UNAVAILABLE).forEach { readiness ->
            cachePort.readiness = readiness
            owner.prefetchNextTrack()
            requireNotNull(owner.inFlightJob).join()
            assertNotNull("$readiness keeps the url", owner.consume("key-2", QUEUE[1]))
        }

        assertEquals(listOf("key-2", "key-2"), cachePort.preparedKeys)
        assertEquals(0, cachePort.cacheSizeReads)
    }

    @Test
    fun `a song that is already cached whole keeps its copy when a better stream is found`() = runTest {
        val (owner, port) = fixture()
        port.resolve = { directResult() }
        cachePort.completeKeys += "key-2"

        owner.prefetchNextTrack()
        requireNotNull(owner.inFlightJob).join()

        assertTrue("synchronizing would delete the old copy", cachePort.synchronizedKeys.isEmpty())
        assertEquals("https://cdn.test/2.mp3", owner.consumedUrl("key-2", QUEUE[1]))
    }

    @Test
    fun `a failing media prefetch keeps the prefetched url`() = runTest {
        val (owner, port) = fixture()
        port.resolve = { directResult() }
        cachePort.cacheSizeFailure = IllegalStateException("cache closed")

        owner.prefetchNextTrack()
        val job = requireNotNull(owner.inFlightJob)
        job.join()

        assertFalse("the failure stays inside the media prefetch", job.isCancelled)
        assertEquals(1, cachePort.cacheSizeReads)
        assertEquals("https://cdn.test/2.mp3", owner.consumedUrl("key-2", QUEUE[1]))
    }

    @Test
    fun `a prepared server prefetch occupies the slot until its task gives up`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (owner, port) = fixture()
            val account = FakeSubsonicAccount(SERVER_REF)
            serverPort.repository = account.repository
            cachePort.cacheInstance = mock(Cache::class.java)
            cachePort.cacheSize = 64L * 1024 * 1024
            port.playlist = listOf(QUEUE[0], PLAYABLE_SERVER_SONG)

            owner.prefetchNextTrack()
            val serverJob = requireNotNull(owner.inFlightJob)
            assertEquals("key-8", owner.inFlightKey)
            owner.prefetchNextTrack()
            assertSame("the same server target is not restarted", serverJob, owner.inFlightJob)

            account.revision = 2L
            advanceUntilIdle()

            assertTrue(serverJob.isCompleted)
            assertNull(owner.inFlightJob)
            assertEquals("a stale account resolves nothing", 0, account.playbackRequests)
        } finally {
            Dispatchers.resetMain()
        }
    }

    private suspend fun GenericUrlPrefetchOwner.consumedUrl(key: String, song: SongItem): String? =
        (consume(key, song) as? SongUrlResult.Success)?.url

    private fun directResult() = SongUrlResult.Success(
        url = "https://cdn.test/2.mp3",
        audioInfo = PlaybackAudioInfo(source = PlaybackAudioSource.NETEASE),
        expectedContentLength = 4_096L
    )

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
        val SERVER_REF = ServerSongRef("00000000-0000-0000-0000-000000000008", "song-8")
        val PLAYABLE_SERVER_SONG = SongItem(
            id = 8L,
            name = "Playable server song",
            artist = "Artist",
            album = "Album",
            albumId = 0L,
            durationMs = 180_000L,
            coverUrl = null,
            channelId = ServerSongRef.CHANNEL,
            audioId = SERVER_REF.audioId,
            mediaUri = SERVER_REF.mediaUri
        )
    }
}
