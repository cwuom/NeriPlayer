package moe.ouom.neriplayer.util.media

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import androidx.test.core.app.ApplicationProvider
import coil.ImageLoader
import coil.memory.MemoryCache
import coil.request.ImageRequest
import coil.request.SuccessResult
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.CoroutineContext
import moe.ouom.neriplayer.core.player.lan.artwork.LanQueueArtworkStore
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.media.LanMediaServer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
class LanQueueArtworkFetcherTest {
    @Test(timeout = 20_000) fun memberCoilRendersBiliAndYouTubeQueueCoversWithoutContactingEitherProvider() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val externalRequests = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            if (chain.request().url.host == "127.0.0.1") chain.proceed(chain.request())
            else {
                externalRequests.incrementAndGet()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(503)
                    .message("Public network unavailable").body(ByteArray(0).toResponseBody()).build()
            }
        }.build()
        val server = LanMediaServer()
        val urls = listOf("https://i0.hdslb.com/bfs/archive/cover.jpg",
            "https://lh3.googleusercontent.com/abc123=w226-h226-l90-rj")
        for (url in urls) {
            val id = UUID.nameUUIDFromBytes("lan-queue-artwork:$url".toByteArray(Charsets.UTF_8)).toString()
            server.publishLazyArtwork(id) { PNG }
        }
        server.start(5_000, true)
        val clientType = Class.forName("moe.ouom.neriplayer.core.player.lan.artwork.LanQueueArtworkClient")
        val client = clientType.getConstructor(OkHttpClient::class.java).newInstance(http)
        val store = LanQueueArtworkStore::class.java.getDeclaredField("current").apply { isAccessible = true }
        val previous = store.get(null)
        val imageLoader = ImageLoader.Builder(context).okHttpClient(http).memoryCache(null).diskCache(null)
            .components {
                add(LanQueueArtworkCacheInterceptor())
                add(LanQueueArtworkKeyer())
                add(LanQueueArtworkFetcher.Factory())
            }.build()
        try {
            clientType.getMethod("setEndpoint", HttpUrl::class.java, Int::class.javaPrimitiveType, String::class.java)
                .invoke(client, "http://127.0.0.1/ws".toHttpUrl(), server.listeningPort, server.grant("coil-member"))
            val queue = LanQueueState(entries = urls.mapIndexed { index, url ->
                val channel = if (index == 0) "bilibili" else "youtubeMusic"
                LanQueueEntry("$index", ListenTogetherTrack("$channel:$index", channel, "$index",
                    name = "Song", artist = "Artist", coverUrl = url))
            })
            clientType.getMethod("update", LanQueueState::class.java).invoke(client, queue)
            store.set(null, client)
            for (url in urls) {
                val result = imageLoader.execute(ImageRequest.Builder(context).data(url).size(1).allowHardware(false).build())
                assertTrue("the member must render host artwork while public networking fails", result is SuccessResult)
                val drawable = (result as SuccessResult).drawable
                assertTrue(drawable is BitmapDrawable)
                val bitmap = (drawable as BitmapDrawable).bitmap
                assertEquals(1, bitmap.width)
                assertEquals(1, bitmap.height)
                assertEquals(Color.BLUE, bitmap.getPixel(0, 0))
            }
            assertEquals(0, externalRequests.get())
        } finally {
            store.set(null, previous)
            (client as Closeable).close()
            imageLoader.shutdown()
            server.stop()
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdown()
        }
    }

    @Test(timeout = 20_000) fun roomArtworkUsesItsOwnMemoryCacheInsteadOfTheNormalPublicCover() =
        verifyMemoryIsolation(explicitKey = false)

    @Test(timeout = 20_000) fun explicitPlaybackMemoryKeysAlsoKeepRoomArtworkOutOfNormalPlayback() =
        verifyMemoryIsolation(explicitKey = true)

    @Test(timeout = 20_000) fun anOrdinaryRequestCannotSwitchToRoomArtworkAfterItsPublicCacheKeyWasChosen() =
        verifyMemoryIsolation(explicitKey = false, enterDuringDispatch = true)

    private fun verifyMemoryIsolation(explicitKey: Boolean, enterDuringDispatch: Boolean = false) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val publicRequests = AtomicInteger()
        val url = "https://i0.hdslb.com/bfs/archive/private-override.jpg"
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            if (chain.request().url.host == "127.0.0.1") chain.proceed(chain.request())
            else {
                publicRequests.incrementAndGet()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                    .message("Public cover").header("Content-Type", "image/png").body(GREEN_PNG.toResponseBody()).build()
            }
        }.build()
        val server = LanMediaServer()
        val id = UUID.nameUUIDFromBytes("lan-queue-artwork:$url".toByteArray(Charsets.UTF_8)).toString()
        server.publishLazyArtwork(id) { PNG }
        server.start(5_000, true)
        val clientType = Class.forName("moe.ouom.neriplayer.core.player.lan.artwork.LanQueueArtworkClient")
        val client = clientType.getConstructor(OkHttpClient::class.java).newInstance(http)
        val store = LanQueueArtworkStore::class.java.getDeclaredField("current").apply { isAccessible = true }
        val previous = store.get(null)
        val imageLoader = ImageLoader.Builder(context).okHttpClient(http).diskCache(null)
            .memoryCache(MemoryCache.Builder(context).maxSizeBytes(1024 * 1024).build())
            .components {
                add(LanQueueArtworkCacheInterceptor())
                add(LanQueueArtworkKeyer())
                add(LanQueueArtworkFetcher.Factory())
            }.build()
        suspend fun color(dispatcher: CoroutineDispatcher? = null): Int {
            val builder = ImageRequest.Builder(context).data(url).size(1).allowHardware(false)
            if (explicitKey) builder.memoryCacheKey(MemoryCache.Key("mini-player-cover", mapOf("visual" to "retained")))
            if (dispatcher != null) builder.fetcherDispatcher(dispatcher)
            val result = imageLoader.execute(builder.build())
            assertTrue(result is SuccessResult)
            return ((result as SuccessResult).drawable as BitmapDrawable).bitmap.getPixel(0, 0)
        }
        val gate = if (enterDuringDispatch) GateDispatcher() else null
        try {
            store.set(null, null)
            val ordinary = gate?.let { async { color(it) } }
            if (gate == null) assertEquals(Color.GREEN, color())
            else withTimeout(3_000) { gate.entered.await() }
            clientType.getMethod("setEndpoint", HttpUrl::class.java, Int::class.javaPrimitiveType, String::class.java)
                .invoke(client, "http://127.0.0.1/ws".toHttpUrl(), server.listeningPort, server.grant("memory-member"))
            clientType.getMethod("update", LanQueueState::class.java).invoke(client, LanQueueState(entries = listOf(
                LanQueueEntry("0", ListenTogetherTrack("bilibili:1", "bilibili", "1",
                    name = "Song", artist = "Artist", coverUrl = url))
            )))
            store.set(null, client)
            if (gate != null) {
                gate.release()
                assertEquals("the already keyed public request must not switch to the newly joined host", Color.GREEN,
                    requireNotNull(ordinary).await())
            }
            assertEquals("entering the room must not reuse the member's public image", Color.BLUE, color())
            store.set(null, null)
            (client as Closeable).close()
            assertEquals("leaving the room must restore the normal public image", Color.GREEN, color())
            assertEquals("normal public artwork should remain in its own memory cache", 1, publicRequests.get())
        } finally {
            gate?.release()
            store.set(null, previous)
            (client as Closeable).close()
            imageLoader.shutdown()
            server.stop()
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdown()
        }
    }

    private class GateDispatcher : CoroutineDispatcher() {
        val entered = CompletableDeferred<Unit>()
        private val lock = Any()
        private val waiting = mutableListOf<Pair<CoroutineContext, Runnable>>()
        private var released = false

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            val queued = synchronized(lock) {
                if (released) false else { waiting += context to block; true }
            }
            if (queued) entered.complete(Unit) else Dispatchers.IO.dispatch(context, block)
        }

        fun release() {
            val pending = synchronized(lock) {
                released = true
                waiting.toList().also { waiting.clear() }
            }
            pending.forEach { (context, block) -> Dispatchers.IO.dispatch(context, block) }
        }
    }

    private companion object {
        val PNG = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGNgYPj/HwADAgH/5ncLrgAAAABJRU5ErkJggg=="
        )
        val GREEN_PNG = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGNg+M/wHwAEAQH/cetH5QAAAABJRU5ErkJggg=="
        )
    }
}
