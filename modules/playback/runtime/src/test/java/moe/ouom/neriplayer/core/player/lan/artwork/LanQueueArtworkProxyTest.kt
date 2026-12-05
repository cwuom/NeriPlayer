package moe.ouom.neriplayer.core.player.lan.artwork

import java.io.Closeable
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.lan.LanQueueEntry
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.ltw.track.ListenTogetherTrack
import moe.ouom.neriplayer.lanltw.media.LanMediaServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Call
import okhttp3.EventListener
import org.junit.Assert.*
import org.junit.Test

class LanQueueArtworkProxyTest {
    @Test fun visibleBiliAndYouTubeCoversLoadLazilyThroughTheAuthenticatedHost() = runBlocking {
        val reads = mutableListOf<Pair<String, Int>>()
        val queue = queue(listOf(BILI_COVER, YOUTUBE_COVER))
        Fixture(queue) { url, size -> reads += url to size; PNG }.use { room ->
            assertTrue(reads.isEmpty())
            assertEquals(401, room.read(BILI_COVER, authorized = false).first)
            assertTrue(reads.isEmpty())
            for (url in listOf(BILI_COVER, YOUTUBE_COVER)) {
                val request = LanQueueArtworkStore.request(url)
                assertNotNull("current member queue artwork must use the host", request)
                assertArrayEquals(PNG, request!!.load())
            }
            assertEquals(listOf(BILI_COVER to 128, YOUTUBE_COVER to 128), reads)
            assertEquals(listOf(BILI_COVER, YOUTUBE_COVER), queue.entries.map { it.track.coverUrl })
        }
    }

    @Test fun privateAndUnlistedUrlsNeverBecomeHostArtworkRequests() {
        Fixture(queue(listOf(BILI_COVER, "https://private.example/cover.jpg"))) { _, _ -> PNG }.use {
            assertNotNull(LanQueueArtworkStore.request(BILI_COVER))
            assertNull(LanQueueArtworkStore.request(YOUTUBE_COVER))
            assertNull(LanQueueArtworkStore.request("https://private.example/cover.jpg"))
            assertNull(LanQueueArtworkStore.request("file:///storage/emulated/0/private.jpg"))
        }
    }

    @Test fun queueChangesRetireOldArtworkAndInvalidateAlreadyCreatedRequests() = runBlocking {
        Fixture(queue(listOf(BILI_COVER))) { _, _ -> PNG }.use { room ->
            val request = LanQueueArtworkStore.request(BILI_COVER)
            assertNotNull(request)
            assertArrayEquals(PNG, request!!.load())
            room.host.update(queue(listOf(YOUTUBE_COVER)))
            room.client.update(queue(listOf(YOUTUBE_COVER)))
            assertNull(LanQueueArtworkStore.request(BILI_COVER))
            assertEquals(404, room.read(BILI_COVER).first)
            try { request.load(); fail("removed artwork request must be cancelled") }
            catch (_: CancellationException) {}
        }
    }

    @Test fun theHostEvictsOldThumbnailsInsteadOfRetainingTheEntireQueue() {
        val urls = List(65) { "https://i0.hdslb.com/bfs/archive/$it.jpg" }
        val reads = AtomicInteger()
        Fixture(queue(urls)) { _, _ -> reads.incrementAndGet(); PNG }.use { room ->
            for (url in urls) assertEquals(200, room.read(url).first)
            assertEquals(65, reads.get())
            assertEquals(200, room.read(urls.first()).first)
            assertEquals(66, reads.get())
        }
    }

    @Test fun theHostAlsoBoundsThumbnailBytesWhenFewerThanSixtyFourImagesAreLarge() {
        val urls = List(33) { "https://i0.hdslb.com/bfs/archive/$it.jpg" }
        val large = ByteArray(256 * 1024) { 1 }
        val reads = AtomicInteger()
        Fixture(queue(urls)) { _, _ -> reads.incrementAndGet(); large }.use { room ->
            for (url in urls) assertEquals(200, room.read(url).first)
            assertEquals(33, reads.get())
            assertEquals(200, room.read(urls.first()).first)
            assertEquals(34, reads.get())
        }
    }

    @Test fun leavingTheRoomRemovesTheFetcherAndCancelsExistingArtworkRequests() = runBlocking {
        Fixture(queue(listOf(BILI_COVER))) { _, _ -> PNG }.use { room ->
            val request = LanQueueArtworkStore.request(BILI_COVER)
            assertNotNull(request)
            LanQueueArtworkStore.clear(room.client)
            room.client.close()
            assertNull(LanQueueArtworkStore.request(BILI_COVER))
            try { request!!.load(); fail("old room cannot issue artwork traffic") }
            catch (_: CancellationException) {}
        }
    }

    @Test fun changingTheQueueCancelsRemovedArtworkReadsBeforeTheyBlockNewThumbnails() = runBlocking {
        val received = AtomicInteger()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val http = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun requestHeadersEnd(call: Call, request: Request) { received.incrementAndGet() }
        }).build()
        Fixture(queue(listOf(BILI_COVER, YOUTUBE_COVER)), http) { url, _ ->
            if (url == BILI_COVER) { entered.complete(Unit); release.await() }
            PNG
        }.use { room ->
            supervisorScope {
                val pending = List(2) {
                    async(Dispatchers.IO) { requireNotNull(LanQueueArtworkStore.request(BILI_COVER)).load() }
                }
                withTimeout(3_000) {
                    entered.await()
                    while (received.get() < 2) delay(10)
                }
                room.client.update(queue(listOf(YOUTUBE_COVER)))
                withTimeout(1_000) { while (pending.any { !it.isCompleted }) delay(10) }
                assertTrue("obsolete HTTP reads must release both member permits", pending.all { it.isCancelled })
                release.complete(Unit)
                assertArrayEquals(PNG, requireNotNull(LanQueueArtworkStore.request(YOUTUBE_COVER)).load())
            }
        }
    }

    private class Fixture(queue: LanQueueState, val http: OkHttpClient = OkHttpClient(),
        load: suspend (String, Int) -> ByteArray?) : Closeable {
        val server = LanMediaServer()
        val host = LanQueueArtworkHost(server, load)
        val client = LanQueueArtworkClient(http)
        private val token: String

        init {
            server.start(5_000, true)
            token = server.grant("artwork-member")
            host.update(queue)
            client.setEndpoint("http://127.0.0.1/ws".toHttpUrl(), server.listeningPort, token)
            client.update(queue)
            LanQueueArtworkStore.install(client)
        }

        fun read(url: String, authorized: Boolean = true): Pair<Int, ByteArray> {
            val id = UUID.nameUUIDFromBytes("lan-queue-artwork:$url".toByteArray(Charsets.UTF_8))
            val builder = Request.Builder().url("http://127.0.0.1:${server.listeningPort}/media/$id")
            if (authorized) builder.header("Authorization", "Bearer $token")
            return http.newCall(builder.build()).execute().use { it.code to it.body.bytes() }
        }

        override fun close() {
            LanQueueArtworkStore.clear(client)
            client.close()
            host.close()
            server.stop()
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdown()
        }
    }

    private fun queue(urls: List<String>) = LanQueueState(entries = urls.mapIndexed { index, url ->
        val youtube = "googleusercontent" in url
        val channel = if (youtube) "youtubeMusic" else "bilibili"
        LanQueueEntry("$index", ListenTogetherTrack("$channel:$index", channel, "$index", name = "Song $index",
            artist = "Artist", coverUrl = url))
    })

    private companion object {
        const val BILI_COVER = "https://i0.hdslb.com/bfs/archive/cover.jpg"
        const val YOUTUBE_COVER = "https://lh3.googleusercontent.com/abc123=w226-h226-l90-rj"
        val PNG = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGNgYPj/HwADAgH/5ncLrgAAAABJRU5ErkJggg=="
        )
    }
}
