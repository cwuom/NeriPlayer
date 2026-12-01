package moe.ouom.neriplayer.core.player.lan.media

import java.io.InputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.core.player.lan.relay.LanRelayContent
import moe.ouom.neriplayer.core.player.lan.relay.LanRelayOrigin
import moe.ouom.neriplayer.core.player.lan.relay.LanCompleteAudioSnapshot
import moe.ouom.neriplayer.lanltw.media.LanMediaServer
import moe.ouom.neriplayer.lanltw.media.LanMediaStreamInput
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class LanHostAudioPublicationTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun anUncachedSongPublishesAndServesItsPrefixWithoutWaitingForTheTail() = runBlocking {
        val server = LanMediaServer()
        val client = OkHttpClient()
        val tail = CountDownLatch(1)
        val closes = AtomicInteger()
        val bytes = ByteArray(128 * 1024) { (it % 251).toByte() }
        val id = UUID.randomUUID().toString()
        val content = object : LanRelayContent {
            override fun open(offset: Long, limit: Long?): LanMediaStreamInput {
                val end = (offset + (limit ?: (bytes.size - offset))).toInt()
                val input = object : InputStream() {
                    private var position = offset.toInt()
                    override fun read(): Int {
                        val one = ByteArray(1)
                        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255
                    }
                    override fun read(buffer: ByteArray, off: Int, len: Int): Int {
                        if (position >= end) return -1
                        if (position >= 64 * 1024) check(tail.await(5, TimeUnit.SECONDS))
                        val count = minOf(len, end - position, 64 * 1024)
                        bytes.copyInto(buffer, off, position, position + count)
                        position += count
                        return count
                    }
                }
                return LanMediaStreamInput(input, end - offset)
            }
            override fun close() { closes.incrementAndGet(); tail.countDown() }
        }
        val origin = LanRelayOrigin("audio/mpeg", bytes.size.toLong(), content)
        var publication: LanHostAudioPublication? = null
        try {
            server.start(5000, true)
            val token = server.grant("member")
            publication = withTimeoutOrNull(1_000) {
                LanHostAudioPublication.publish(server, id, origin.mime, null, null, origin)
            }
            assertNotNull("publication must not download the entire song before members can prepare", publication)
            assertEquals(1L, tail.count)
            assertEquals(0, closes.get())
            assertNull(checkNotNull(publication).resource.sha256)
            val request = Request.Builder().url("http://127.0.0.1:${server.listeningPort}/media/$id")
                .header("Authorization", "Bearer $token").header("Range", "bytes=0-1023").build()
            client.newCall(request).execute().use { response ->
                assertEquals(206, response.code)
                assertArrayEquals(bytes.copyOf(1024), response.body.bytes())
            }
            assertEquals("reading a prefix must not release or consume the tail", 1L, tail.count)
            publication.close()
            publication.close()
            assertEquals("the published origin has one owner", 1, closes.get())
        } finally {
            publication?.close()
            tail.countDown()
            server.stop()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test fun aVerifiedCachedFileKeepsItsLeaseWhenThePublicationIsRetired() {
        val server = LanMediaServer()
        val bytes = ByteArray(1024) { (it % 251).toByte() }
        val file = temporary.newFile().apply { writeBytes(bytes) }
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val snapshot = LanCompleteAudioSnapshot(file, hash, bytes.size.toLong())
        val id = UUID.randomUUID().toString()
        val publication = LanHostAudioPublication.publish(server, id, "audio/mpeg", "lossless", snapshot, null)
        try {
            assertEquals(hash, publication.resource.sha256)
            assertEquals("lossless", publication.resource.qualityKey)
            val lease = checkNotNull(server.borrowCompleteAudio(id))
            publication.close()
            assertArrayEquals(bytes, lease.file.readBytes())
            assertNull(server.borrowCompleteAudio(id))
            assertTrue(file.exists())
            lease.close()
            assertFalse(file.exists())
        } finally {
            publication.close()
            server.stop()
        }
    }

    @Test fun failedStreamPublicationClosesTheUntransferredOrigin() {
        val server = LanMediaServer()
        val closes = AtomicInteger()
        server.stop()
        val origin = LanRelayOrigin("audio/mpeg", null, object : LanRelayContent {
            override fun open(offset: Long, limit: Long?): LanMediaStreamInput = throw IOException("must not read")
            override fun close() { closes.incrementAndGet() }
        })
        assertThrows(IllegalStateException::class.java) {
            LanHostAudioPublication.publish(server, UUID.randomUUID().toString(), origin.mime, null, null, origin)
        }
        assertEquals(1, closes.get())
    }

    @Test fun failedCachedPublicationDeletesTheUntransferredSnapshot() {
        val server = LanMediaServer()
        val file = temporary.newFile().apply { writeText("audio") }
        val snapshot = LanCompleteAudioSnapshot(file, "a".repeat(64), file.length())
        server.stop()
        assertThrows(IllegalStateException::class.java) {
            LanHostAudioPublication.publish(server, UUID.randomUUID().toString(), "audio/mpeg", null, snapshot, null)
        }
        assertFalse(file.exists())
    }
}
