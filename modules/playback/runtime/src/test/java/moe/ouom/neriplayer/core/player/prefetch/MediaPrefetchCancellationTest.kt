@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.prefetch

import android.app.Application
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.engine.datasource.ConditionalHttpDataSourceFactory
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.host.PlayerEnvironment
import moe.ouom.neriplayer.core.player.host.PlayerListenTogetherAccess
import moe.ouom.neriplayer.core.player.host.PlayerPresentationHost
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.data.model.youtube.auth.YouTubeAuthBundle
import moe.ouom.neriplayer.data.traffic.TrafficStatsRepository
import moe.ouom.neriplayer.platform.bilibili.auth.BiliCookieRepository
import moe.ouom.neriplayer.platform.youtube.auth.YouTubeAuthRepository
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class MediaPrefetchCancellationTest {
    @get:Rule val temporary = TemporaryFolder()
    private val server = MockWebServer()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val entered = CountDownLatch(1)
    private val transportCall = AtomicReference<Call?>()
    private var awaitHeaders = false
    private lateinit var client: OkHttpClient
    private lateinit var factory: ConditionalHttpDataSourceFactory
    private lateinit var database: StandaloneDatabaseProvider
    private lateinit var cache: SimpleCache
    private val previousCache = PlayerManager.cache
    private val previousFactory = PlayerManager.conditionalHttpFactory
    private val applicationField = PlayerManager::class.java.getDeclaredField("application").apply { isAccessible = true }
    private val previousApplication = applicationField.get(null)
    private val registry = PlayerDependencies::class.java.getDeclaredField("registry").apply { isAccessible = true }.get(null)
    private val environmentField = registry.javaClass.getDeclaredField("environment").apply { isAccessible = true }
    private val previousEnvironment = environmentField.get(registry)

    @Before
    fun start() {
        server.start()
        client = OkHttpClient.Builder()
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .eventListener(object : EventListener() {
                override fun requestHeadersEnd(call: Call, request: Request) {
                    transportCall.set(call)
                    if (awaitHeaders) entered.countDown()
                }

                override fun responseBodyStart(call: Call) {
                    if (!awaitHeaders) entered.countDown()
                }
            })
            .build()
        val cookies = mock(BiliCookieRepository::class.java)
        `when`(cookies.cookieFlow).thenReturn(MutableStateFlow(emptyMap()))
        val auth = mock(YouTubeAuthRepository::class.java)
        `when`(auth.authFlow).thenReturn(MutableStateFlow(YouTubeAuthBundle()))
        factory = ConditionalHttpDataSourceFactory(OkHttpDataSource.Factory(client), cookies, auth)
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repositories = mock(PlayerRepositoryDependencies::class.java)
        `when`(repositories.sharedOkHttpClient).thenReturn(client)
        `when`(repositories.trafficStatsRepo).thenReturn(mock(TrafficStatsRepository::class.java))
        environmentField.set(registry, null)
        PlayerDependencies.install(PlayerEnvironment(app, repositories,
            mock(PlayerDownloadAccess::class.java), mock(PlayerListenTogetherAccess::class.java),
            mock(PlayerPresentationHost::class.java), { false }, { Job().apply { complete() } }))
        PlayerManager.application = app
        database = StandaloneDatabaseProvider(app)
        cache = SimpleCache(temporary.newFolder(), NoOpCacheEvictor(), database)
        PlayerManager.cache = cache
        PlayerManager.conditionalHttpFactory = factory
    }

    @After
    fun stop() {
        scope.cancel()
        transportCall.get()?.cancel()
        client.dispatcher.cancelAll()
        factory.close()
        PlayerManager.cache = previousCache
        PlayerManager.conditionalHttpFactory = previousFactory
        applicationField.set(null, previousApplication)
        environmentField.set(registry, previousEnvironment)
        cache.release()
        database.close()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
        server.close()
    }

    @Test
    fun cancellationStopsABlockedHttpOpen() = blockedHttp(open = true)

    @Test
    fun cancellationStopsABlockedHttpRead() = blockedHttp(open = false)

    private fun blockedHttp(open: Boolean) = runBlocking {
        awaitHeaders = open
        val response = MockResponse.Builder().body("x".repeat(TARGET_BYTES))
        if (open) response.onResponseStart(SocketEffect.Stall) else response.onResponseBody(SocketEffect.Stall)
        server.enqueue(response.build())
        val worker = scope.async {
            PlayerManager.mediaPrefetcher.prefetchIntoPlayerCache(server.url("/audio").toString(), KEY, TARGET_BYTES.toLong())
        }
        val stopped: Boolean
        val callCancelled: Boolean
        try {
            assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
            stopped = withTimeoutOrNull(2_000L) { worker.cancelAndJoin(); true } == true
            callCancelled = transportCall.get()?.isCanceled() == true
        } finally {
            transportCall.get()?.cancel()
            client.dispatcher.cancelAll()
            withTimeout(5_000L) { worker.join() }
        }
        assertTrue("job cancellation must stop the blocking HTTP operation", stopped)
        assertTrue("job cancellation must reach the prefetch HTTP call", callCancelled)
    }

    @Test
    fun anOccupiedCacheHoleAvoidsUpstreamAndRemainsCancellable() = runBlocking {
        val hole = requireNotNull(cache.startReadWrite(KEY, 0L, TARGET_BYTES.toLong()))
        PlayerManager.cache = object : Cache by cache {
            override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan {
                entered.countDown()
                return cache.startReadWrite(key, position, length)
            }
        }
        server.enqueue(MockResponse.Builder().body("x".repeat(TARGET_BYTES)).build())
        val worker = scope.async {
            PlayerManager.mediaPrefetcher.prefetchIntoPlayerCache(server.url("/audio").toString(), KEY, TARGET_BYTES.toLong())
        }
        val stopped: Boolean
        val requestsWhileLocked: Int
        try {
            assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
            stopped = withTimeoutOrNull(2_000L) { worker.cancelAndJoin(); true } == true
            requestsWhileLocked = server.requestCount
        } finally {
            cache.releaseHoleSpan(hole)
            client.dispatcher.cancelAll()
            withTimeout(5_000L) { worker.join() }
        }
        assertTrue("prefetch cancellation must not wait for an unrelated cache writer", stopped)
        assertEquals("an occupied cache hole must not trigger an uncached HTTP download", 0, requestsWhileLocked)
    }

    @Test
    fun anUncancelledPrefetchStoresTheActualResponseBytes() = runBlocking {
        server.enqueue(MockResponse.Builder().body("audio-payload").build())

        val bytes = PlayerManager.mediaPrefetcher.prefetchIntoPlayerCache(server.url("/audio").toString(), KEY, TARGET_BYTES.toLong())

        assertEquals(13L, bytes)
        val cachedFile = requireNotNull(cache.getCachedSpans(KEY).single().file)
        assertEquals("audio-payload", cachedFile.readText())
    }

    private companion object {
        const val KEY = "cancelled-media-prefetch"
        const val TARGET_BYTES = 256 * 1024
    }
}
