@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.prefetch

import android.content.Context
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.core.player.heartbeat.DislikesFixture
import moe.ouom.neriplayer.core.player.heartbeat.dislikedSong
import moe.ouom.neriplayer.core.player.url.CachePrefetchReadiness
import moe.ouom.neriplayer.core.player.url.CachedPlaybackDescriptorSynchronizationResult
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import okhttp3.Call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

@OptIn(ExperimentalCoroutinesApi::class)
class ServerMediaPrefetcherTest {
    private val cachePort = FakePrefetchCachePort()
    private val port = FakeServerMediaPrefetchPort()
    private val demand = PlaybackDemandTracker()
    private var prefetcher = ServerMediaPrefetcher(port, cachePort, demand)
    private val account = FakeSubsonicAccount(REF)
    private val network = FakeNetworkContext()
    private val player = readyServerPlayer()
    private val cache = mock(Cache::class.java)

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

    @Test
    fun `a task is prepared only for a server song of an available account`() {
        cachePort.cacheInstance = cache
        cachePort.cacheSize = CACHE_SIZE
        port.repository = account.repository

        assertNull("not a server song", prefetcher.prepare(OTHER_SONG))
        account.revision = null
        assertNull("account unavailable", prefetcher.prepare(SONG))
        account.revision = 1L
        assertNotNull(prefetcher.prepare(SONG))
    }

    @Test
    fun `only the next queued server track of a ready player may prefetch`() = runServerTest {
        readyForPrefetch()
        assertTrue("ready next track", prefetcher.canStartServerPrefetch(REF.cacheKey))

        demand.replace(REF.cacheKey, "play")
        assertFalse("playback demand on the key", prefetcher.canStartServerPrefetch(REF.cacheKey))
        demand.clear("played")

        `when`(player.shuffleModeEnabled).thenReturn(true)
        assertTrue("shuffle plays the reordered queue in order", prefetcher.canStartServerPrefetch(REF.cacheKey))
        `when`(player.shuffleModeEnabled).thenReturn(false)

        port.repeat = Player.REPEAT_MODE_ONE
        assertFalse("repeat one", prefetcher.canStartServerPrefetch(REF.cacheKey))
        port.repeat = Player.REPEAT_MODE_OFF

        port.playlist = listOf(CURRENT, OTHER_SONG, SONG)
        assertFalse("the server song is not next", prefetcher.canStartServerPrefetch(REF.cacheKey))
        DislikesFixture(dislikedSong(OTHER_SONG)).installedDuring {
            assertTrue("the song before it is passed over", prefetcher.canStartServerPrefetch(REF.cacheKey))
        }
    }

    @Test
    fun `repeat all wraps to the first track but a single track has no next one`() = runServerTest {
        readyForPrefetch()
        port.playlist = listOf(SONG, CURRENT)
        port.index = 1
        assertFalse("end of the queue", prefetcher.canStartServerPrefetch(REF.cacheKey))

        port.repeat = Player.REPEAT_MODE_ALL
        assertTrue("wrapped to the first track", prefetcher.canStartServerPrefetch(REF.cacheKey))

        `when`(player.shuffleModeEnabled).thenReturn(true)
        assertFalse("a shuffled wrap reshuffles the queue", prefetcher.canStartServerPrefetch(REF.cacheKey))
        `when`(player.shuffleModeEnabled).thenReturn(false)

        port.playlist = listOf(SONG)
        port.index = 0
        assertFalse("a single track is not its own next track", prefetcher.canStartServerPrefetch(REF.cacheKey))
    }

    @Test
    fun `metered retries and paused playback skip disk until wifi and playback are ready`() = runServerTest {
        readyForPrefetch()
        var probes = 0
        cachePort.onWriteCheck = { probes++ }
        `when`(network.connectivity.isActiveNetworkMetered).thenReturn(true)
        runTask()
        assertEquals(120, port.playerChecks)
        assertEquals(0, probes)
        assertEquals(0, account.playbackRequests)

        `when`(network.connectivity.isActiveNetworkMetered).thenReturn(false)
        `when`(player.isPlaying).thenReturn(false)
        assertFalse(prefetcher.canStartServerPrefetch(REF.cacheKey))
        assertEquals(0, probes)
        `when`(player.isPlaying).thenReturn(true)
        runTask()
        assertEquals(1, probes)
        assertEquals(1, account.playbackRequests)
    }

    @Test
    fun `the disk probe runs off the player thread`() = runServerTest {
        readyForPrefetch()
        val playerThread = Thread.currentThread()
        var probeThread: Thread? = null
        cachePort.onWriteCheck = { probeThread = Thread.currentThread() }
        val realIo = ServerMediaPrefetcher(port, cachePort, demand)
        assertTrue(realIo.canStartServerPrefetch(REF.cacheKey))
        assertTrue(requireNotNull(probeThread) !== playerThread)
    }

    @Test
    fun `a network that turns metered during the disk check blocks the prefetch`() = runServerTest {
        readyForPrefetch()
        account.playback = { SUCCESS }
        val task = requireNotNull(prefetcher.prepare(SONG))
        cachePort.onWriteCheck = { `when`(network.connectivity.isActiveNetworkMetered).thenReturn(true) }

        assertFalse(prefetcher.canStartServerPrefetch(REF.cacheKey))
        `when`(network.connectivity.isActiveNetworkMetered).thenReturn(false)
        task.run()

        assertEquals("the song was not looked up on the server", 0, account.playbackRequests)
    }

    @Test
    fun `metered missing or unreadable networks block the prefetch`() = runServerTest {
        readyForPrefetch()
        `when`(network.connectivity.isActiveNetworkMetered).thenReturn(true)
        assertFalse("metered network", prefetcher.canStartServerPrefetch(REF.cacheKey))

        `when`(network.connectivity.activeNetwork).thenReturn(null)
        assertFalse("no active network", prefetcher.canStartServerPrefetch(REF.cacheKey))

        `when`(network.connectivity.activeNetwork).thenThrow(SecurityException("network state permission revoked"))
        assertFalse("unreadable network state", prefetcher.canStartServerPrefetch(REF.cacheKey))

        `when`(network.context.getSystemService(Context.CONNECTIVITY_SERVICE)).thenReturn(null)
        assertFalse("no connectivity service", prefetcher.canStartServerPrefetch(REF.cacheKey))
    }

    @Test
    fun `a cellular network the carrier calls unmetered is not free`() {
        val capabilities = mock(NetworkCapabilities::class.java)
        val active = network.connectivity.activeNetwork
        `when`(network.connectivity.getNetworkCapabilities(active)).thenReturn(capabilities)
        `when`(network.connectivity.isActiveNetworkMetered).thenReturn(false)
        assertTrue(network.context.isOnFreeNetwork())

        `when`(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)).thenReturn(true)
        assertFalse("cellular", network.context.isOnFreeNetwork())

        `when`(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)).thenReturn(false)
        `when`(network.connectivity.isActiveNetworkMetered).thenReturn(true)
        assertFalse("a metered hotspot", network.context.isOnFreeNetwork())
    }

    @Test
    fun `only a readable cellular network counts as mobile data`() {
        val capabilities = mock(NetworkCapabilities::class.java)
        val active = network.connectivity.activeNetwork
        assertFalse("nothing known about the network", network.context.isOnMobileData())

        `when`(network.connectivity.getNetworkCapabilities(active)).thenReturn(capabilities)
        assertFalse("not cellular", network.context.isOnMobileData())

        `when`(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)).thenReturn(true)
        assertTrue("cellular, although it is not metered", network.context.isOnMobileData())

        `when`(network.connectivity.getNetworkCapabilities(active)).thenThrow(SecurityException("network state permission revoked"))
        assertFalse("unreadable network state", network.context.isOnMobileData())

        `when`(network.context.getSystemService(Context.CONNECTIVITY_SERVICE)).thenReturn(null)
        assertFalse("no connectivity service", network.context.isOnMobileData())
    }

    @Test
    fun `an unusable player cache blocks the prefetch`() = runServerTest {
        readyForPrefetch()
        cachePort.writable = false
        assertFalse("cache owner refuses writes", prefetcher.canStartServerPrefetch(REF.cacheKey))

        cachePort.writable = true
        cachePort.cacheSize = 0L
        assertFalse("media cache disabled", prefetcher.canStartServerPrefetch(REF.cacheKey))

        cachePort.cacheSize = CACHE_SIZE
        cachePort.cacheInstance = null
        assertFalse("cache released", prefetcher.canStartServerPrefetch(REF.cacheKey))
    }

    @Test
    fun `a short buffer is enough only near the end of a track of known length`() = runServerTest {
        readyForPrefetch()
        `when`(player.totalBufferedDuration).thenReturn(3_000L)
        `when`(player.currentPosition).thenReturn(178_000L)
        assertTrue("buffer covers the rest of the track", prefetcher.canStartServerPrefetch(REF.cacheKey))

        `when`(player.duration).thenReturn(C.TIME_UNSET)
        assertFalse("unknown duration needs the full buffer", prefetcher.canStartServerPrefetch(REF.cacheKey))
    }

    @Test
    fun `an account change while waiting for the buffer abandons the task`() = runServerTest {
        readyForPrefetch()
        `when`(player.isPlaying).thenReturn(false)
        val task = requireNotNull(prefetcher.prepare(SONG))
        launch {
            delay(1_000L)
            account.revision = 2L
        }

        task.run()

        assertTrue("the task waited for the buffer: checks=${port.playerChecks}", port.playerChecks > 2)
        assertEquals("a stale account resolves no URL", 0, account.playbackRequests)
    }

    @Test
    fun `the task waits for a ready buffer and stops when the URL does not resolve`() = runServerTest {
        readyForPrefetch()
        `when`(player.isPlaying).thenReturn(false)
        val task = requireNotNull(prefetcher.prepare(SONG))
        launch {
            delay(600L)
            `when`(player.isPlaying).thenReturn(true)
        }

        task.run()

        assertEquals(1, account.playbackRequests)
        assertTrue("a failed resolve touches no cache: ${cachePort.synchronizedKeys}", cachePort.synchronizedKeys.isEmpty())
    }

    @Test
    fun `a zero byte budget leaves the cache alone`() = runServerTest {
        readyForPrefetch()
        // 八分之一的缓存预算不足一字节
        cachePort.cacheSize = 7L
        account.playback = { SUCCESS }

        runTask()

        assertEquals(1, account.playbackRequests)
        assertTrue(cachePort.synchronizedKeys.isEmpty())
    }

    @Test
    fun `playback demand or an account change during the resolve stops before the cache is touched`() =
        runServerTest {
            readyForPrefetch()
            account.playback = {
                demand.replace(REF.cacheKey, "play")
                SUCCESS
            }
            runTask()
            assertTrue("playback claimed the key", cachePort.synchronizedKeys.isEmpty())

            demand.clear("played")
            account.playback = {
                account.revision = 2L
                SUCCESS
            }
            runTask()
            assertEquals(2, account.playbackRequests)
            assertTrue("the account changed", cachePort.synchronizedKeys.isEmpty())
        }

    @Test
    fun `a rejected descriptor a cached prefix or an unrepairable cache skips the download`() = runServerTest {
        readyForPrefetch()
        account.playback = { SUCCESS }

        cachePort.synchronization = CachedPlaybackDescriptorSynchronizationResult.CACHE_UNUSABLE
        runTask()
        assertEquals(listOf(REF.cacheKey), cachePort.synchronizedKeys)
        assertTrue("rejected descriptor", cachePort.preparedKeys.isEmpty())

        cachePort.synchronization = CachedPlaybackDescriptorSynchronizationResult.APPLIED
        `when`(cache.isCached(eq(REF.cacheKey), eq(0L), anyLong())).thenReturn(true)
        runTask()
        assertTrue("prefix already cached", cachePort.preparedKeys.isEmpty())

        `when`(cache.isCached(eq(REF.cacheKey), eq(0L), anyLong())).thenReturn(false)
        cachePort.readiness = CachePrefetchReadiness.UNAVAILABLE
        runTask()
        assertEquals(listOf(REF.cacheKey), cachePort.preparedKeys)
        assertEquals("every cache mutation was allowed", listOf(true, true, true, true), cachePort.mutationGuards)
    }

    @Test
    fun `a playback claim during cache preparation stops the download before it starts`() = runServerTest {
        readyForPrefetch()
        account.playback = { SUCCESS }
        cachePort.onPrepare = { demand.replace(REF.cacheKey, "play") }

        runTask()

        assertEquals(listOf(REF.cacheKey), cachePort.preparedKeys)
        assertEquals("the cache guard refuses once playback owns the key", listOf(true, false), cachePort.mutationGuards)
    }

    @Test
    fun `a prefix read stops at the target size`() = runBlocking {
        val source = ScriptedSource()

        val bytes = readServerPrefetch(source, mock(DataSpec::class.java), 100_000L, calls())

        assertEquals(100_000L, bytes)
        assertEquals(listOf(65_536, 34_464), source.requestedLengths)
        assertTrue(source.closed)
    }

    @Test
    fun `end of input or an invalid read count ends the prefix early`() = runBlocking {
        val spec = mock(DataSpec::class.java)

        assertEquals(1_000L, readServerPrefetch(ScriptedSource(1_000, C.RESULT_END_OF_INPUT), spec, 100_000L, calls()))
        assertEquals(500L, readServerPrefetch(ScriptedSource(500, C.RESULT_NOTHING_READ), spec, 100_000L, calls()))
    }

    @Test
    fun `a prefetch that has to yield neither opens nor keeps reading`() = runBlocking {
        val spec = mock(DataSpec::class.java)
        val unopened = ScriptedSource()
        assertEquals(0L, readServerPrefetch(unopened, spec, 100_000L, calls()) { false })
        assertFalse(unopened.opened)
        assertTrue(unopened.closed)

        // 打开前和第一次读取前各放行一次，第二次读取前让路
        var allowedChecks = 2
        val yielded = ScriptedSource()
        assertEquals(65_536L, readServerPrefetch(yielded, spec, 200_000L, calls()) { allowedChecks-- > 0 })
        assertEquals(listOf(65_536), yielded.requestedLengths)
    }

    private fun readyForPrefetch() {
        cachePort.cacheInstance = cache
        cachePort.cacheSize = CACHE_SIZE
        port.repository = account.repository
        port.playerInitialized = true
        port.exoPlayer = player
        port.playlist = listOf(CURRENT, SONG)
        port.appContext = network.context
    }

    private suspend fun runTask() = requireNotNull(prefetcher.prepare(SONG)).run()

    private fun calls() = PrefetchCallFactory(mock(Call.Factory::class.java))

    private fun runServerTest(block: suspend TestScope.() -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        prefetcher = ServerMediaPrefetcher(port, cachePort, demand, StandardTestDispatcher(testScheduler))
        try {
            block()
        } finally {
            Dispatchers.resetMain()
        }
    }

    /** 按脚本返回读取结果，脚本用完后每次都读满请求的长度 */
    private class ScriptedSource(vararg results: Int) : DataSource {
        private val script = ArrayDeque(results.toList())
        val requestedLengths = mutableListOf<Int>()
        @Volatile var opened = false
        @Volatile var closed = false

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            opened = true
            return C.LENGTH_UNSET.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            requestedLengths += length
            return script.removeFirstOrNull() ?: length
        }

        override fun getUri(): Uri? = null

        override fun close() {
            closed = true
        }
    }

    private companion object {
        const val CACHE_SIZE = 64L * 1024 * 1024
        val REF = ServerSongRef("00000000-0000-0000-0000-000000000001", "song-1")
        val SONG = SongItem(
            1L, "Server song", "Artist", "Album", 0L, 180_000L, null,
            channelId = ServerSongRef.CHANNEL, audioId = REF.audioId, mediaUri = REF.mediaUri
        )
        val CURRENT = SongItem(2L, "Current song", "Artist", "Album", 0L, 180_000L, null)
        val OTHER_SONG = SongItem(3L, "Other song", "Artist", "Album", 0L, 180_000L, null)
        val SUCCESS = SongUrlResult.Success(
            url = REF.resourceUrl(),
            expectedContentLength = 4_096L,
            cacheKeyOverride = REF.cacheKey
        )
    }
}
