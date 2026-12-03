package moe.ouom.neriplayer.core.player.lan

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.data.model.lan.LanAction
import moe.ouom.neriplayer.lanltw.media.LanMediaServer
import moe.ouom.neriplayer.lanltw.media.LanMediaStreamInput
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanStreamingRecoveryInstrumentedTest {
    @Test(timeout = 25_000)
    fun aStreamingStallRequestsRoomAlignmentBeforeTheMissingBytesArrive() = runBlocking {
        val dataSize = 96_000 * 30
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(48_000).putInt(96_000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(dataSize).array()
        val total = header.size + dataSize.toLong()
        val prefixEnd = header.size + 96_000L * 3
        val tail = CountDownLatch(1)
        val server = LanMediaServer()
        val id = UUID.randomUUID().toString()
        try {
            server.start(30_000, true)
            val token = server.grant("streaming-stall")
            server.publishStream(id, "audio/wav", total) { offset, length ->
                val end = offset + (length ?: (total - offset))
                val closed = AtomicBoolean()
                LanMediaStreamInput(object : InputStream() {
                    private var position = offset
                    override fun read(): Int {
                        val one = ByteArray(1)
                        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255
                    }
                    override fun read(bytes: ByteArray, off: Int, len: Int): Int {
                        if (position >= end) return -1
                        while (position >= prefixEnd && !tail.await(100, TimeUnit.MILLISECONDS)) {
                            if (closed.get()) throw IOException("closed")
                        }
                        val available = if (position < prefixEnd) minOf(end, prefixEnd) else end
                        val count = minOf(len.toLong(), available - position).toInt()
                        for (index in 0 until count) {
                            val cursor = position + index
                            bytes[off + index] = if (cursor < header.size) header[cursor.toInt()] else 0
                        }
                        position += count
                        return count
                    }
                    override fun close() { closed.set(true) }
                }, end - offset)
            }
            withContext(Dispatchers.Main) {
                var requested = false
                var errors = 0
                val audio = LanMedia3AudioEngine(InstrumentationRegistry.getInstrumentation().targetContext,
                    false, { _, _, _ -> }, {}, {}, { errors++ }, onRefilled = { requested = true })
                try {
                    val url = "http://127.0.0.1:${server.listeningPort}/media/$id".toHttpUrl()
                    assertTrue(audio.prepare(id, url, token, "audio/wav", 0))
                    val action = LanAction("PLAY", id, 0.0)
                    assertTrue(audio.diagnostics(), audio.arm(action, 0))
                    assertTrue(audio.diagnostics(), audio.commit(action, SystemClock.elapsedRealtime() + 1_000.0, 0.0, 0))
                    val recovered = withTimeoutOrNull(8_000) { while (!requested) delay(20); true } == true
                    assertTrue("recovery=$requested errors=$errors ${audio.diagnostics()}", recovered)
                    delay(500)
                    assertEquals("room recovery must not wait for local buffering to finish", 1L, tail.count)
                    assertEquals("waiting for room recovery must not report a source failure", 0, errors)
                    assertTrue(audio.diagnostics(), "speed=1.0 " in audio.diagnostics())
                } finally { tail.countDown(); audio.release() }
            }
        } finally { tail.countDown(); server.stop() }
    }
}
