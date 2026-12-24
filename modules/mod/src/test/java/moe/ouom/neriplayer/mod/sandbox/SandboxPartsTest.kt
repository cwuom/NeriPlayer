package moe.ouom.neriplayer.mod.sandbox

import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import moe.ouom.neriplayer.mod.engine.ScriptEngine
import moe.ouom.neriplayer.mod.engine.ScriptFailure
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        val isolate = isolate(watchdog)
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

    private val idleEngine = object : ScriptEngine {
        override fun check(source: String, fileName: String, budgetMillis: Long, isModule: Boolean) = Unit
        override fun evaluate(source: String, fileName: String, budgetMillis: Long, isModule: Boolean) = Unit
        override fun dispatch(type: String, payload: String?, budgetMillis: Long): String? = null
        override fun cancel() = Unit
        override fun collectGarbage() = Unit
        override fun memoryUsedBytes(): Long = 0
        override fun close() = Unit
    }

    private fun isolate(watchdog: TurnWatchdog) = ModIsolate(IsolateBoot("{}", emptyList()), RecordingInbox(), watchdog, { idleEngine })

    /** 隔离进程崩溃以后，主进程还能从共用的内存里读出当时是谁在执行 */
    @Test
    fun withoutSharedMemoryModsStillRun() {
        val board = TurnBoard.create { throw IllegalStateException("cannot be mapped") }
        assertNull(board.memory)
        assertEquals(0, board.slotOf("a.b"))
        assertTrue("nobody can be named then", board.running().isEmpty())
        board.close()
    }

    @Test
    fun theBoardTellsWhichModsWereRunning() {
        val memory = ByteBuffer.allocate(2)
        var released = 0
        val board = TurnBoard(null, memory.asReadOnlyBuffer()) { released++ }
        val marks = TurnMarks()
        val watchdog = TurnWatchdog(60_000, System::currentTimeMillis, onTurn = marks::mark) {}
        val mods = listOf("a.b", "c.d", "e.f").associateWith { isolate(watchdog) }
        mods.forEach { (id, isolate) -> marks.seat(isolate, board.slotOf(id)) }
        assertEquals("a mod keeps its place", 0, board.slotOf("a.b"))

        mods.values.forEach(watchdog::enter)
        assertTrue("there is no memory yet", board.running().isEmpty())
        marks.open(memory)
        mods.values.forEach(watchdog::enter)
        assertEquals("the third one does not fit", setOf("a.b", "c.d"), board.running())
        watchdog.exit(mods.getValue("a.b"))
        assertEquals(setOf("c.d"), board.running())
        marks.leave(mods.getValue("c.d"))
        assertTrue("a stopped mod is not running", board.running().isEmpty())
        watchdog.enter(mods.getValue("c.d"))
        assertTrue(board.running().isEmpty())

        watchdog.enter(mods.getValue("a.b"))
        marks.clear()
        watchdog.enter(mods.getValue("a.b"))
        assertTrue("whoever got stuck was already named", board.running().isEmpty())
        marks.open(memory)
        watchdog.enter(mods.getValue("a.b"))
        assertEquals(setOf("a.b"), board.running())
        val restarted = isolate(watchdog)
        marks.seat(restarted, board.slotOf("a.b"))
        watchdog.enter(restarted)
        watchdog.exit(mods.getValue("a.b"))
        marks.leave(mods.getValue("a.b"))
        assertEquals("the old one is gone, the new one is at work", setOf("a.b"), board.running())
        watchdog.exit(restarted)
        assertTrue(board.running().isEmpty())
        repeat(2) { board.close() }
        assertEquals("nothing is read once the memory is gone", emptySet<String>() to 1, board.running() to released)
    }

    /** 叫它停下时，它可能还在执行。这时整个进程崩掉的话，不能只剩下旁边那个看着像是它弄的 */
    @Test
    fun aStoppedModCountsUntilItsLastTurnIsOver() {
        val memory = ByteBuffer.allocate(2)
        val board = TurnBoard(null, memory.asReadOnlyBuffer())
        val marks = TurnMarks().apply { open(memory) }
        val watchdog = TurnWatchdog(60_000, System::currentTimeMillis, onTurn = marks::mark) {}
        val busy = CountDownLatch(1)
        val go = CountDownLatch(1)
        val gone = CountDownLatch(1)
        var whileClosing = emptySet<String>()
        val engine = object : ScriptEngine by idleEngine {
            override fun dispatch(type: String, payload: String?, budgetMillis: Long): String? {
                busy.countDown()
                go.await()
                return null
            }

            override fun close() {
                whileClosing = board.running()
            }
        }
        // Android 的线程池一关就取消所有排着队的，电脑上的 Java 会把到点的做完
        val executor = object : ScheduledThreadPoolExecutor(1) {
            override fun shutdown() {
                queue.clear()
                super.shutdown()
            }
        }
        val isolate = ModIsolate(IsolateBoot("{}", listOf(IsolateScript("a.js", ""))), RecordingInbox(), watchdog, { engine }, executor = executor)
        marks.seat(isolate, board.slotOf("a.b"))
        isolate.start()
        assertTrue(busy.await(10, TimeUnit.SECONDS))
        isolate.stop {
            marks.leave(isolate)
            gone.countDown()
        }
        assertEquals("it was only asked to stop", setOf("a.b"), board.running())
        go.countDown()
        assertTrue(gone.await(10, TimeUnit.SECONDS))
        assertEquals("giving the engine back is its work too", setOf("a.b"), whileClosing)
        assertTrue("the thread is given back as well", executor.awaitTermination(10, TimeUnit.SECONDS))
        isolate.deliver("late", null)
        assertTrue(board.running().isEmpty())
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
    fun everyCipherModeOpensWhatItSealed() {
        val key = ByteArray(16) { it.toByte() }
        val data = "a message longer than one block".toByteArray()
        for ((mode, iv) in listOf("cbc" to ByteArray(16), "ecb" to null, "ctr" to ByteArray(16), "gcm" to ByteArray(12))) {
            val sealed = transform("cipher.encrypt", "aes-128-$mode", data, key, iv)
            assertArrayEquals(mode, data, transform("cipher.decrypt", "aes-128-$mode", sealed, key, iv))
            // 流式的两种不补齐，gcm 多出 16 字节校验值
            val extra = mapOf("cbc" to 32 - data.size, "ecb" to 32 - data.size, "ctr" to 0, "gcm" to 16).getValue(mode)
            assertEquals(mode, data.size + extra, sealed.size)
        }
        val sealed = transform("cipher.encrypt", "aes-128-gcm", data, key, ByteArray(12))
        sealed[0] = (sealed[0] + 1).toByte()
        assertThrows(GeneralSecurityException::class.java) { transform("cipher.decrypt", "aes-128-gcm", sealed, key, ByteArray(12)) }
    }

    @Test
    fun aPublicKeyEncryptsWithEveryPadding() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair()
        val plain = Base64.getEncoder().encodeToString(pair.public.encoded)
        val pem = "-----BEGIN PUBLIC KEY-----\n${plain.chunked(64).joinToString("\n")}\n-----END PUBLIC KEY-----\n"
        val data = "secret".toByteArray()
        for ((padding, name) in listOf("pkcs1" to "PKCS1Padding", "oaep" to "OAEPWithSHA-1AndMGF1Padding")) {
            val sealed = transform("rsa.$padding", pem, data)
            val opened = Cipher.getInstance("RSA/ECB/$name").apply { init(Cipher.DECRYPT_MODE, pair.private) }.doFinal(sealed)
            assertArrayEquals(padding, data, opened)
        }
        assertArrayEquals("LX scripts use the old name", transform("rsa.none", pem, data), transform("rsa.encrypt", plain, data))
        assertThrows(IllegalArgumentException::class.java) { transform("rsa.later", pem, data) }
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
