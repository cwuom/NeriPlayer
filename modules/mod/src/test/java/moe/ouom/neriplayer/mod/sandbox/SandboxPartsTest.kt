package moe.ouom.neriplayer.mod.sandbox

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import moe.ouom.neriplayer.mod.engine.ScriptEngine
import moe.ouom.neriplayer.mod.engine.ScriptFailure
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxPartsTest {
    private class RecordingInbox : IsolateOutbox {
        val messages = CopyOnWriteArrayList<Pair<String, String?>>()
        val faults = CopyOnWriteArrayList<ScriptFailure>()
        override fun message(method: String, payload: String?) { messages += method to payload }
        override fun fault(failure: ScriptFailure, message: String) { faults += failure }
    }

    private fun transform(operation: String, text: String? = null, vararg data: ByteArray?): ByteArray =
        ScriptTransforms.apply(operation, text, data.getOrNull(0), data.getOrNull(1), data.getOrNull(2))

    @Test
    fun largeMessagesAreReassembledAndOversizedOnesRejected() {
        val inbox = RecordingInbox()
        val host = InboundHost(inbox)
        val text = "x".repeat(BinderOutbox.CHUNK_CHARS * 2 + 5)
        BinderOutbox(host) {}.message("log", text)
        BinderOutbox(host) {}.message("ready", null)
        assertEquals(listOf("log" to text, "ready" to null), inbox.messages.toList())
        repeat(200) { host.message("log", "y".repeat(BinderOutbox.CHUNK_CHARS), true) }
        assertEquals(listOf(ScriptFailure.OutOfMemory), inbox.faults.toList())
    }

    @Test
    fun closedHostIgnoresLateMessages() {
        val inbox = RecordingInbox()
        InboundHost(inbox).apply {
            close()
            message("request", "{}", false)
            fault(0, "late")
        }
        assertTrue(inbox.messages.isEmpty() && inbox.faults.isEmpty())
    }

    @Test
    fun watchdogReportsOnlyIsolatesStuckInsideNativeCode() {
        val clock = AtomicLong(0)
        val stuck = CountDownLatch(1)
        val watchdog = TurnWatchdog(20, clock::get) { stuck.countDown() }
        val engine = object : ScriptEngine {
            override fun evaluate(source: String, fileName: String, budgetMillis: Long) = Unit
            override fun dispatch(type: String, payload: String?, budgetMillis: Long): String? = null
            override fun cancel() = Unit
            override fun collectGarbage() = Unit
            override fun memoryUsedBytes(): Long = 0
            override fun close() = Unit
        }
        val isolate = ModIsolate(IsolateBoot("{}", emptyList()), RecordingInbox(), watchdog, { engine })
        watchdog.enter(isolate)
        watchdog.exit(isolate)
        clock.set(100)
        assertFalse(stuck.await(80, TimeUnit.MILLISECONDS))
        watchdog.enter(isolate)
        clock.set(500)
        assertTrue(stuck.await(2, TimeUnit.SECONDS))
        isolate.stop()
        isolate.stop()
    }

    @Test
    fun encodingsAndDigests() {
        assertEquals("ff0a", String(transform("hex.encode", null, byteArrayOf(-1, 10))))
        assertArrayEquals(byteArrayOf(-1, 10), transform("hex.decode", "FF0a"))
        assertArrayEquals(byteArrayOf(-1, -2), transform("base64.decode", " __4 "))
        assertEquals("中", ScriptTransforms.decodeUtf8("ä¸\u00AD"))
        val hmac = transform("hmac.sha256", null, "key".toByteArray(), "The quick brown fox jumps over the lazy dog".toByteArray())
        assertTrue(String(transform("hex.encode", null, hmac)).startsWith("f7bc83f430538424"))
        for ((name, size) in mapOf("md5" to 16, "sha1" to 20, "sha256" to 32, "sha512" to 64)) {
            assertEquals(size, transform("digest.$name", null, ByteArray(0)).size)
        }
    }

    @Test
    fun cipherRoundTripAndCompression() {
        val key = ByteArray(32) { it.toByte() }
        val iv = ByteArray(16)
        val data = "secret".toByteArray()
        val sealed = transform("cipher.encrypt", "aes-256-cbc", data, key, iv)
        assertArrayEquals(data, transform("cipher.decrypt", "AES-256-CBC", sealed, key, iv))
        val packed = transform("zlib.deflate", null, ByteArray(20_000))
        assertTrue(packed.size < 200)
        assertEquals(20_000, transform("zlib.inflate", null, packed).size)
    }

    @Test
    fun invalidArgumentsFailInsteadOfGuessing() {
        val bomb = transform("zlib.deflate", null, ByteArray(17 * 1024 * 1024))
        val attempts: List<() -> ByteArray> = listOf(
            { transform("zlib.inflate", null, bomb) },
            { transform("zlib.inflate", null, byteArrayOf(0x78)) },
            { transform("cipher.encrypt", "aes-128-cbc", ByteArray(1), ByteArray(5), ByteArray(16)) },
            { transform("cipher.encrypt", "des-cbc", ByteArray(1), ByteArray(8), null) },
            { transform("hex.decode", "abc") },
            { transform("hex.decode", "zz") },
            { transform("random", "-1") },
            { transform("random", "1e9") },
            { transform("digest.crc", null, ByteArray(1)) },
            { transform("digest.md5") },
            { transform("utf8.unknown", "") },
            { transform("whatever") }
        )
        attempts.forEach { assertThrows(IllegalArgumentException::class.java) { it() } }
    }
}
