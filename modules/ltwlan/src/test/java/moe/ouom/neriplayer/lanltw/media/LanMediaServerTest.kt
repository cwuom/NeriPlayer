package moe.ouom.neriplayer.lanltw.media

import java.net.ConnectException
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.lan.LanLocalMedia
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanMediaServerTest {
    @get:Rule val temporary = TemporaryFolder()
    @Before fun registerDiskSpace() {
        ShadowStatFs.registerStats(temporary.root, 100_000, 90_000, 80_000)
    }

    @Test fun artworkIsLoadedOnlyAfterAnAuthorizedGetAndIsRetiredWithTheQueue() {
        val server = LanMediaServer()
        val id = UUID.randomUUID().toString()
        val loads = AtomicInteger()
        val bytes = "png thumbnail".toByteArray()
        server.publishLazyArtwork(id) { loads.incrementAndGet(); bytes }
        assertEquals(0, loads.get())
        server.start(5000, true)
        val client = OkHttpClient()
        val url = "http://127.0.0.1:${server.listeningPort}/media/$id"
        val token = server.grant("artwork-member")
        fun request(authorized: Boolean) = client.newCall(Request.Builder().url(url).apply {
            if (authorized) header("Authorization", "Bearer $token")
        }.build()).execute()
        try {
            request(false).use { assertEquals(401, it.code) }
            assertEquals(0, loads.get())
            request(true).use {
                assertEquals(200, it.code)
                assertEquals(bytes.size.toLong(), it.body.contentLength())
                assertArrayEquals(bytes, it.body.bytes())
            }
            assertEquals(1, loads.get())
            server.retire(id)
            request(true).use { assertEquals(404, it.code) }
        } finally {
            server.stop(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun slowArtworkDoesNotUseTheAudioOrPresentationTransferSlots() {
        val server = LanMediaServer()
        val ready = CountDownLatch(2)
        val release = CountDownLatch(1)
        val id = UUID.randomUUID().toString()
        server.publishLazyArtwork(id) { ready.countDown(); release.await(5, TimeUnit.SECONDS); byteArrayOf(1) }
        val audio = UUID.randomUUID().toString()
        val file = temporary.newFile().apply { writeText("audio") }
        server.publishCompleteAudio(audio, file, "audio/mpeg")
        server.start(5000, true)
        val client = OkHttpClient()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        val token = server.grant("artwork-member")
        fun request(media: String) = client.newCall(Request.Builder()
            .url("http://127.0.0.1:${server.listeningPort}/media/$media")
            .header("Authorization", "Bearer $token").build()).execute()
        val pending = (1..2).map { pool.submit { request(id).use { it.body.bytes() }; Unit } }
        try {
            assertTrue("two visible thumbnails should be loading", ready.await(2, TimeUnit.SECONDS))
            request(id).use { assertEquals(503, it.code) }
            request(audio).use { assertEquals(200, it.code); assertEquals("audio", it.body.string()) }
        } finally {
            release.countDown(); pending.forEach { it.get(5, TimeUnit.SECONDS) }
            pool.shutdown(); server.stop(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun missingOrOversizedArtworkFailsWithoutSendingAnUnboundedBody() {
        val server = LanMediaServer()
        val missing = UUID.randomUUID().toString()
        val large = UUID.randomUUID().toString()
        server.publishLazyArtwork(missing) { null }
        server.publishLazyArtwork(large) { ByteArray(256 * 1024 + 1) }
        server.start(5000, true)
        val client = OkHttpClient()
        val token = server.grant("artwork-member")
        try {
            for (id in listOf(missing, large)) {
                client.newCall(Request.Builder().url("http://127.0.0.1:${server.listeningPort}/media/$id")
                    .header("Authorization", "Bearer $token").build()).execute().use {
                        assertEquals(503, it.code)
                        assertTrue(it.body.bytes().size < 1024)
                    }
            }
        } finally { server.stop(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown() }
    }

    @Test fun theHostReadsThePublishedFileWithoutAnHttpRoundTripAndKeepsItUntilRelease() {
        val server = LanMediaServer()
        val file = temporary.newFile().apply { writeText("complete audio") }
        val id = UUID.randomUUID().toString()
        server.publishCompleteAudio(id, file, "audio/mpeg")
        val candidate = server.borrowCompleteAudio(id)
        assertNotNull("the host must borrow its already verified complete file", candidate)
        val lease = requireNotNull(candidate)
        try {
            assertSame(file, lease.file)
            assertEquals(14L, lease.byteLength)
            assertEquals("complete audio", lease.file.readText())
            server.retire(id)
            assertTrue(file.exists())
            assertNull(server.borrowCompleteAudio(id))
        } finally { lease.close(); server.stop() }
        assertFalse(file.exists())
        lease.close()
    }

    @Test fun stoppingTheServerKeepsAnExistingHostLeaseButRejectsNewOnes() {
        val server = LanMediaServer()
        val file = temporary.newFile().apply { writeText("complete audio") }
        val id = UUID.randomUUID().toString()
        server.publishCompleteAudio(id, file, "audio/mpeg")
        val candidate = server.borrowCompleteAudio(id)
        assertNotNull("server must retain a file while the host uses it", candidate)
        val lease = requireNotNull(candidate)
        server.stop()
        assertTrue(file.exists())
        assertNull(server.borrowCompleteAudio(id))
        lease.close()
        assertFalse(file.exists())
    }

    @Test fun closingOneHostLeaseTwiceCannotDeleteAnotherReadersAudio() {
        val server = LanMediaServer()
        val file = temporary.newFile().apply { writeText("complete audio") }
        val id = UUID.randomUUID().toString()
        server.publishCompleteAudio(id, file, "audio/mpeg")
        val first = server.borrowCompleteAudio(id)
        val second = server.borrowCompleteAudio(id)
        assertNotNull(first)
        assertNotNull(second)
        server.retire(id)
        requireNotNull(first).close()
        first.close()
        assertTrue("another active reader still owns this file", file.exists())
        requireNotNull(second).close()
        assertFalse(file.exists())
        server.stop()
    }

    @Test fun borrowedOrModifiedSourcesCannotBecomeTrustedHostAudio() {
        val server = LanMediaServer()
        val file = temporary.newFile().apply { writeText("complete audio") }
        val borrowed = UUID.randomUUID().toString()
        val full = UUID.randomUUID().toString()
        try {
            server.publishBorrowed(borrowed, LanReadableMedia.file(file), "audio/mpeg")
            server.publishCompleteAudio(full, file, "audio/mpeg")
            assertNull(server.borrowCompleteAudio(borrowed))
            file.writeText("changed")
            assertNull(server.borrowCompleteAudio(full))
        } finally { server.stop() }
    }

    @Test fun interruptedCompleteDownloadsResumeFromTheVerifiedPartialBytes() =
        assertInterruptedDownloadResumes()

    @Test fun resumedDownloadRetriesBackpressureWithoutDiscardingVerifiedPartialBytes() =
        assertInterruptedDownloadResumes(backpressure = true)

    private fun assertInterruptedDownloadResumes(backpressure: Boolean = false) = runBlocking {
        val bytes = ByteArray(256 * 1024 + 17) { (it % 251).toByte() }
        val opens = AtomicInteger()
        val server = LanMediaServer()
        val id = UUID.randomUUID().toString()
        server.publishStream(id, "audio/mpeg", bytes.size.toLong()) { offset, limit ->
            val input = if (opens.incrementAndGet() == 1) bytes.copyOfRange(0, 65536).inputStream() else bytes.inputStream()
            input.skip(offset)
            LanMediaStreamInput(input, limit ?: bytes.size.toLong() - offset)
        }
        val ranges = java.util.Collections.synchronizedList(mutableListOf<String?>())
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val range = request.header("Range")
            ranges += range
            if (backpressure && range != null && ranges.size in 2..4) {
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(503).message("Service Unavailable").body("".toResponseBody("text/plain".toMediaType())).build()
            } else chain.proceed(request)
        }.build()
        server.start(5000, true)
        try {
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val resource = moe.ouom.neriplayer.data.model.lan.LanFileResource(id, hash, bytes.size.toLong(), "audio/mpeg")
            val progress = mutableListOf<Long>()
            val file = LanMediaDownload(client).fetchResource(
                okhttp3.HttpUrl.Builder().scheme("http").host("127.0.0.1").build(),
                server.listeningPort, server.grant("resume-member"), resource, temporary.newFolder(),
                bytes.size.toLong()) { received, _ -> progress += received }
            assertArrayEquals(bytes, file.readBytes())
            val attempts = if (backpressure) 4 else 1
            assertEquals(listOf(null) + List(attempts) { "bytes=65536-" }, ranges)
            assertTrue(progress.zipWithNext().all { (previous, next) -> next > previous })
            assertTrue(file.delete())
        } finally {
            server.stop(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun completeAudioAllowsEveryMemberToDownloadWithoutTheLegacyTwoReaderQueue() {
        val server = LanMediaServer()
        val file = temporary.newFile()
        java.io.RandomAccessFile(file, "rw").use { it.setLength(32L * 1024 * 1024) }
        val id = UUID.randomUUID().toString()
        server.publishCompleteAudio(id, file, "audio/mpeg")
        server.start(5000, true)
        val client = OkHttpClient()
        val responses = mutableListOf<okhttp3.Response>()
        try {
            repeat(16) { index ->
                val response = client.newCall(Request.Builder()
                    .url("http://127.0.0.1:${server.listeningPort}/media/$id")
                    .header("Authorization", "Bearer ${server.grant("full-member-$index")}")
                    .build()).execute()
                responses += response
                assertEquals("member $index was queued behind another complete download", 200, response.code)
            }
            assertTrue(file.exists())
        } finally {
            responses.forEach { it.close() }
            server.stop()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
        assertDeletedSoon(file)
    }

    @Test fun completeAudioSupportsExactRangesForInterruptedDownloads() {
        val server = LanMediaServer()
        val file = temporary.newFile().apply { writeText("abcdef") }
        val id = UUID.randomUUID().toString()
        server.publishCompleteAudio(id, file, "audio/mpeg")
        server.start(5000, true)
        val client = OkHttpClient()
        try {
            client.newCall(Request.Builder().url("http://127.0.0.1:${server.listeningPort}/media/$id")
                .header("Authorization", "Bearer ${server.grant("range-member")}")
                .header("Range", "bytes=3-5").build()).execute().use {
                assertEquals(206, it.code)
                assertEquals("bytes 3-5/6", it.header("Content-Range"))
                assertEquals("bytes", it.header("Accept-Ranges"))
                assertEquals("def", it.body.string())
            }
        } finally {
            server.stop(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
        }
    }
    @Test fun downloaderVerifiesCanonicalContentAndRejectsWrongHash() = kotlinx.coroutines.runBlocking {
        val source = LanFileSnapshot.create(temporary.newFolder()) { "abc".byteInputStream() }
        val server = LanMediaServer()
        val id = UUID.randomUUID().toString()
        server.publish(id, source.file, "audio/mpeg")
        server.start(5000, true)
        val client = OkHttpClient()
        val token = server.grant("member")
        val media = moe.ouom.neriplayer.data.model.lan.LanLocalMedia(id, source.sha256, 3, 1000, "audio/mpeg")
        val directory = temporary.newFolder()
        try {
            val endpoint = okhttp3.HttpUrl.Builder().scheme("http").host("127.0.0.1").port(1234).build()
            val downloader = LanMediaDownload(client)
            val received = downloader.fetch(endpoint, server.listeningPort, token, media, directory)
            assertEquals("abc", received.readText())
            received.delete()
            try {
                downloader.fetch(endpoint, server.listeningPort, token, media.copy(sha256 = "0".repeat(64)), directory)
                fail("Wrong hash accepted")
            } catch (error: IllegalStateException) { assertEquals("AUDIO_CONTENT", error.message) }
            assertTrue(directory.listFiles()!!.isEmpty())
        } finally { server.stop(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown() }
    }
    @Test fun stopRevokesResourcesAndRejectsFurtherPublication() {
        val server = LanMediaServer()
        val file = temporary.newFile().apply { writeText("test") }
        server.publish(UUID.randomUUID().toString(), file, "audio/mpeg")
        server.grant("member")
        server.start(5000, true)
        server.stop()
        assertFalse(file.exists())
        val late = temporary.newFile().apply { writeText("late") }
        try { server.publish(UUID.randomUUID().toString(), late, "audio/mpeg"); fail("Published after stop") }
        catch (expected: IllegalStateException) { assertEquals("LOCAL_TRANSFER", expected.message) }
        assertTrue(late.exists()) // A rejected file still belongs to its caller.
    }
    @Test fun onlyRegisteredResourcesAndActiveMemberCredentialsCanDownload() {
        val server = LanMediaServer()
        val file = temporary.newFile().apply { writeText("synthetic-audio") }
        val id = UUID.randomUUID().toString()
        server.publish(id, file, "audio/mpeg")
        server.start(5000, true)
        val client = OkHttpClient()
        val url = "http://127.0.0.1:${server.listeningPort}/media/$id"
        fun request(token: String? = null, method: String = "GET", target: String = url) =
            client.newCall(Request.Builder().url(target).method(method, null).apply {
                token?.let { header("Authorization", "Bearer $it") }
            }.build()).execute()
        try {
            request().use { assertEquals(401, it.code) }
            val token = server.grant("member")
            request(token).use { assertEquals(200, it.code); assertEquals("synthetic-audio", it.body.string()) }
            request(token, "HEAD").use { assertEquals(200, it.code); assertEquals("15", it.header("Content-Length")); assertEquals(0, it.body.bytes().size) }
            request(token, target = "http://127.0.0.1:${server.listeningPort}/unregistered").use { assertEquals(404, it.code) }
            server.revoke("member")
            request(token).use { assertEquals(401, it.code) }
            val renewed = server.grant("member")
            server.retire(id)
            request(renewed).use { assertEquals(404, it.code) }
            assertDeletedSoon(file)
        } finally { server.stop(); client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown() }
    }

    /** 有一份正由服务线程关闭时，停服务和撤下文件都不等它，文件由那个线程随后删掉 */
    private fun assertDeletedSoon(file: java.io.File) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (file.exists() && System.nanoTime() < deadline) Thread.sleep(5)
        assertFalse(file.exists())
    }

    @Test fun busyAudioTransfersStillAllowMetadataAndBackpressureForEveryMember() = runBlocking {
        val server = LanMediaServer()
        val entered = CountDownLatch(2)
        val release = CountDownLatch(1)
        val clients = List(15) { OkHttpClient() }
        val id = UUID.randomUUID().toString()
        val presentationId = UUID.randomUUID().toString()
        val coverId = UUID.randomUUID().toString()
        server.publish(presentationId, temporary.newFile().apply { writeText("{}") }, "application/json")
        server.publish(coverId, temporary.newFile().apply { writeText("cover") }, "image/png")
        server.publishBorrowed(id, LanReadableMedia(1) {
            object : java.io.ByteArrayInputStream(byteArrayOf(1)) {
                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    entered.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    return super.read(bytes, offset, length)
                }
            }
        }, "audio/mpeg")
        server.start(5000, true)
        val url = "http://127.0.0.1:${server.listeningPort}/media/$id"
        val requests = clients.indices.map { index ->
            Request.Builder().url(url).header("Authorization", "Bearer ${server.grant("member-$index")}").build()
        }
        try {
            val transfers = clients.take(2).mapIndexed { index, client ->
                async(Dispatchers.IO) { client.newCall(requests[index]).execute().use { it.body.bytes() } }
            }
            try {
                withContext(Dispatchers.IO) {
                    assertTrue(entered.await(5, TimeUnit.SECONDS))
                    for ((resource, expected) in listOf(presentationId to "{}", coverId to "cover")) {
                        val request = requests[2].newBuilder().url(url.replace(id, resource)).build()
                        clients[2].newCall(request).execute().use {
                            assertEquals(200, it.code)
                            assertEquals(expected, it.body.string())
                        }
                    }
                    for (index in 2 until clients.size) {
                        clients[index].newCall(requests[index]).execute().use { assertEquals(503, it.code) }
                    }
                }
            } finally { release.countDown() }
            transfers.forEach { assertArrayEquals(byteArrayOf(1), it.await()) }
        } finally {
            server.stop()
            clients.forEach { it.connectionPool.evictAll(); it.dispatcher.executorService.shutdown() }
        }
    }

    @Test fun downloaderRetriesTemporaryConnectionFailure() = runBlocking {
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            if (calls.getAndIncrement() == 0) throw ConnectException("temporary")
            chain.proceed(chain.request())
        }.build()
        val server = LanMediaServer()
        val audio = temporary.newFile().apply { writeText("abc") }
        val digest = MessageDigest.getInstance("SHA-256").digest(audio.readBytes()).joinToString("") { "%02x".format(it) }
        val id = UUID.randomUUID().toString()
        server.publish(id, audio, "audio/mpeg")
        server.start(5000, true)
        try {
            val endpoint = okhttp3.HttpUrl.Builder().scheme("http").host("127.0.0.1").port(1234).build()
            val media = LanLocalMedia(id, digest, 3, 1000, "audio/mpeg")
            val received = LanMediaDownload(client).fetch(endpoint, server.listeningPort, server.grant("member"),
                media, temporary.newFolder())
            assertEquals("abc", received.readText())
            assertEquals(2, calls.get())
        } finally {
            server.stop()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
}
