@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.prefetch

import android.app.Application
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import moe.ouom.neriplayer.core.player.engine.datasource.ConditionalHttpDataSourceFactory
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.core.player.testing.PlayerTestEnvironment
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.data.traffic.TrafficStatsRepository
import moe.ouom.neriplayer.platform.bilibili.auth.BiliCookieRepository
import moe.ouom.neriplayer.platform.youtube.auth.YouTubeAuthRepository
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs

/** 服务端预取真正写入播放缓存的一段：磁盘余量、上游工厂和读取期间的让路监控 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ServerMediaPrefetchCacheWriteTest {
    @get:Rule val temporary = TemporaryFolder()
    private val server = MockWebServer()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val bodyStarted = CountDownLatch(1)
    private val transportCall = AtomicReference<Call?>()
    private val mainExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainDispatcher: ExecutorCoroutineDispatcher = mainExecutor.asCoroutineDispatcher()
    private val cachePort = FakePrefetchCachePort()
    private val port = FakeServerMediaPrefetchPort()
    private val demand = PlaybackDemandTracker()
    private val account = FakeSubsonicAccount(REF)
    private val prefetcher = ServerMediaPrefetcher(port, cachePort, demand)
    private lateinit var client: OkHttpClient
    private lateinit var upstream: ConditionalHttpDataSourceFactory
    private lateinit var database: StandaloneDatabaseProvider
    private lateinit var cache: SimpleCache
    private lateinit var cacheDir: File

    @Before
    fun start() {
        // 生产代码在主线程现读播放器状态，这里用独立线程顶替，避免阻塞 Robolectric 主线程
        Dispatchers.setMain(mainDispatcher)
        server.start()
        client = OkHttpClient.Builder()
            .readTimeout(15, TimeUnit.SECONDS)
            .eventListener(object : EventListener() {
                override fun responseBodyStart(call: Call) {
                    transportCall.set(call)
                    bodyStarted.countDown()
                }
            })
            .build()
        val repositories = mock(PlayerRepositoryDependencies::class.java)
        `when`(repositories.sharedOkHttpClient).thenReturn(client)
        `when`(repositories.trafficStatsRepo).thenReturn(mock(TrafficStatsRepository::class.java))
        PlayerTestEnvironment.install(repositories = repositories)
        val cookies = mock(BiliCookieRepository::class.java)
        `when`(cookies.cookieFlow).thenReturn(MutableStateFlow(emptyMap()))
        val auth = mock(YouTubeAuthRepository::class.java)
        `when`(auth.authFlow).thenReturn(MutableStateFlow(YouTubeAuthBundle()))
        upstream = ConditionalHttpDataSourceFactory(OkHttpDataSource.Factory(client), cookies, auth)
        database = StandaloneDatabaseProvider(ApplicationProvider.getApplicationContext<Application>())
        cache = SimpleCache(temporary.newFolder(), NoOpCacheEvictor(), database)
        cacheDir = temporary.newFolder()
        ShadowStatFs.registerStats(cacheDir, FREE_BLOCKS, FREE_BLOCKS, FREE_BLOCKS)

        cachePort.cacheInstance = cache
        cachePort.cacheSize = 64L * 1024 * 1024
        cachePort.upstream = upstream
        port.repository = account.repository
        port.playerInitialized = true
        port.exoPlayer = readyServerPlayer()
        port.playlist = listOf(CURRENT, SONG)
        port.appContext = FakeNetworkContext(cacheDir).context
    }

    @After
    fun stop() {
        scope.cancel()
        transportCall.get()?.cancel()
        client.dispatcher.cancelAll()
        upstream.close()
        cache.release()
        database.close()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
        server.close()
        PlayerTestEnvironment.reset()
        Dispatchers.resetMain()
        mainDispatcher.close()
    }

    @Test
    fun `an unmetered ready player writes the server prefix into the player cache`() = runBlocking {
        server.enqueue(MockResponse.Builder().body(PAYLOAD).build())
        account.playback = { success(PAYLOAD.length.toLong()) }

        runTask()

        assertEquals(1, server.requestCount)
        val cachedFile = requireNotNull(cache.getCachedSpans(REF.cacheKey).single().file)
        assertEquals(PAYLOAD, cachedFile.readText())
    }

    @Test
    fun `low disk space keeps the speculative read off the network`() = runBlocking {
        ShadowStatFs.registerStats(cacheDir, FREE_BLOCKS, 0, 0)
        account.playback = { success(PAYLOAD.length.toLong()) }

        runTask()

        assertEquals(0, server.requestCount)
        assertTrue(cache.getCachedSpans(REF.cacheKey).isEmpty())
    }

    @Test
    fun `a missing upstream factory keeps the speculative read off the network`() = runBlocking {
        cachePort.upstream = null
        account.playback = { success(PAYLOAD.length.toLong()) }

        runTask()

        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a cache that fills up right before the read keeps it off the network`() =
        assertNothingIsReadAfter { cachePort.writable = false }

    @Test
    fun `a cache that is closed right before the read keeps it off the network`() =
        assertNothingIsReadAfter { cachePort.cacheInstance = null }

    /** 等缓冲、查完地址、开始读之前各查一次，这里只在最后一次出状况 */
    private fun assertNothingIsReadAfter(change: () -> Unit) = runBlocking {
        account.playback = { success(PAYLOAD.length.toLong()) }
        var checks = 0
        cachePort.onWriteCheck = { if (++checks == 3) change() }

        runTask()

        assertEquals("the last check must have been reached", 3, checks)
        assertEquals(0, server.requestCount)
        assertTrue(cache.getCachedSpans(REF.cacheKey).isEmpty())
    }

    @Test
    fun `an account change while reading cancels the server download`() =
        assertStalledReadYields { account.revision = 2L }

    @Test
    fun `playback demand on the key while reading cancels the server download`() =
        assertStalledReadYields { demand.replace(REF.cacheKey, "play") }

    private fun assertStalledReadYields(yieldTrigger: () -> Unit) = runBlocking {
        server.enqueue(
            MockResponse.Builder().body("x".repeat(STALLED_BYTES)).onResponseBody(SocketEffect.Stall).build()
        )
        account.playback = { success(STALLED_BYTES.toLong()) }
        val task = scope.async { runTask() }
        val cancelled: Boolean
        val callCancelled: Boolean
        try {
            assertTrue(withContext(Dispatchers.IO) { bodyStarted.await(5, TimeUnit.SECONDS) })
            // 先等监控在配置有效时巡检一轮，再让配置失效
            val checksAtBodyStart = port.playerChecks
            withTimeout(5_000L) {
                while (port.playerChecks <= checksAtBodyStart) delay(10L)
            }
            yieldTrigger()
            withTimeout(5_000L) { task.join() }
            cancelled = task.isCancelled
            callCancelled = transportCall.get()?.isCanceled() == true
        } finally {
            transportCall.get()?.cancel()
            client.dispatcher.cancelAll()
        }
        assertTrue("the monitor must cancel the speculative download", cancelled)
        assertTrue("the cancellation must reach the HTTP call", callCancelled)
    }

    private suspend fun runTask() = requireNotNull(prefetcher.prepare(SONG)).run()

    private fun success(expectedLength: Long) = SongUrlResult.Success(
        url = server.url("/stream").toString(),
        expectedContentLength = expectedLength,
        cacheKeyOverride = REF.cacheKey
    )

    private companion object {
        const val PAYLOAD = "audio-payload"
        const val STALLED_BYTES = 256 * 1024
        const val FREE_BLOCKS = 4_096
        val REF = ServerSongRef("00000000-0000-0000-0000-000000000002", "song-2")
        val SONG = SongItem(
            2L, "Server song", "Artist", "Album", 0L, 180_000L, null,
            channelId = ServerSongRef.CHANNEL, audioId = REF.audioId, mediaUri = REF.mediaUri
        )
        val CURRENT = SongItem(1L, "Current song", "Artist", "Album", 0L, 180_000L, null)
    }
}
