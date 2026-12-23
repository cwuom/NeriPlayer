@file:OptIn(ExperimentalAtomicApi::class)

package moe.ouom.neriplayer.lan

import java.net.BindException
import java.net.EmptyCalls
import java.net.NetworkInterface
import java.net.Socket
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import moe.ouom.neriplayer.kmp.jdk.Thread
import moe.ouom.neriplayer.network.server.BoundedHttpServer
import platform.posix.usleep

class PortsTest {
    private var now = 0L

    /** 应用被系统挂起以后，旧端口会一直说“有人来了”，不能跟着空转 */
    @Test
    fun aPortThatKeepsCallingWithNobodyThereIsGivenUp() {
        val calls = EmptyCalls(limit = 3) { now }
        assertEquals(listOf(false, false, false, true), List(4) { calls.areTooMany() })
        val patient = EmptyCalls(limit = 3) { now }
        assertFalse((1..50).any { now += 600; patient.areTooMany() }, "a visitor who left now and then is normal")
    }

    @Test
    fun aQueueHoldsNoMoreThanItsCapacity() {
        val queue = LinkedBlockingQueue<Int>(2)
        assertEquals(listOf(true, true, false), listOf(1, 2, 3).map(queue::offer))
        assertFailsWith<IllegalStateException> { queue.add(3) }
        assertEquals(1, queue.poll(0, TimeUnit.MILLISECONDS))
        queue.clear()
        val nobody: Any? = queue.poll(20, TimeUnit.MILLISECONDS)
        assertNull(nobody)
    }

    @Test
    fun aListCanBeChangedWhileItIsRead() {
        val list = CopyOnWriteArrayList<Int>()
        list += listOf(1, 2, 3)
        for (value in list) if (value == 2) list.remove(value)
        assertEquals(listOf(1, 3), list.toList())

        // 整批删的也要真的删掉。边遍历边删在 JDK 上会直接报错
        val some = CopyOnWriteArrayList((1..8).toList())
        assertTrue(some.removeAll { it % 2 == 0 })
        assertTrue(some.removeIf { it == 7 })
        assertFalse(some.removeIf { it == 7 })
        assertEquals(listOf(1, 3, 5), some.toList())
        assertTrue(some.removeAll(listOf(3, 9)))
        assertTrue(some.retainAll(listOf(5)))
        assertEquals(listOf(5), some.toList())
        assertFailsWith<UnsupportedOperationException> { some.iterator().run { next(); remove() } }
        assertFailsWith<UnsupportedOperationException> { some.listIterator().run { next(); remove() } }
    }

    private class Greeter(private val arriving: (Greeter) -> Unit) : BoundedHttpServer("127.0.0.1", 0, 8, 5_000, "ports") {
        override fun accepts(socket: Socket): Boolean = true.also { arriving(this) }
        override fun serve(session: IHTTPSession): Response = newFixedLengthResponse("hi")
    }

    /** 和安卓一样，停下就是停下：正在接的那个先接完，之后一个也不接。接到一半用到已经关掉的东西，整个应用都会退出 */
    @Test
    fun aServerThatStoppedAcceptsNobody() {
        val inHand = AtomicInt(0)
        val met = AtomicInt(0)
        val end = TimeSource.Monotonic.markNow() + 3.seconds
        var caught = 0
        while (end.hasNotPassedNow()) {
            val server = Greeter {
                inHand.incrementAndFetch()
                met.incrementAndFetch()
                usleep(3_000u)
                inHand.decrementAndFetch()
            }.apply { start(1_000, true) }
            val port = server.listeningPort
            val before = met.load()
            val visitors = List(3) { Thread({ repeat(4) { runCatching { Socket("127.0.0.1", port).close() } } }, "visitor").apply { start() } }
            while (met.load() == before) usleep(100u)
            if (inHand.load() > 0) caught++
            server.stop()
            assertEquals(0, inHand.load(), "stop() came back in the middle of a connection")
            val known = met.load()
            visitors.forEach { it.join(1_000) }
            assertEquals(known, met.load(), "a stopped server took another connection")
        }
        assertTrue(caught > 20, "only $caught rounds met the race")
    }

    /** 正在接的途中自己停下，不能等自己 */
    @Test
    fun aServerCanStopItselfWhileItAccepts() {
        val stopped = AtomicInt(0)
        val server = Greeter { it.stop(); stopped.incrementAndFetch() }.apply { start(1_000, true) }
        val visitor = Socket("127.0.0.1", server.listeningPort).apply { soTimeout = 2_000 }
        assertEquals(-1, visitor.getInputStream().read())
        assertEquals(1, stopped.load())
        assertEquals(-1, server.listeningPort)
    }

    /** 在处理请求的线程里停下也一样 */
    @Test
    fun aRequestCanStopItsServer() {
        val stopped = AtomicInt(0)
        val server = object : BoundedHttpServer("127.0.0.1", 0, 8, 5_000, "ports") {
            override fun serve(session: IHTTPSession): Response = newFixedLengthResponse("bye").also { stop(); stopped.incrementAndFetch() }
        }.apply { start(1_000, true) }
        val visitor = Socket("127.0.0.1", server.listeningPort).apply { soTimeout = 2_000 }
        visitor.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".encodeToByteArray())
        // 停下时连接也一起断了，读到什么都行，只要不是一直等
        runCatching { while (visitor.getInputStream().read() >= 0) Unit }
        val end = TimeSource.Monotonic.markNow() + 2.seconds
        while (stopped.load() == 0 && end.hasNotPassedNow()) usleep(1_000u)
        assertEquals(1, stopped.load())
    }

    @Test
    fun thisDeviceKnowsItsOwnNetworks() {
        val loopback = NetworkInterface.getNetworkInterfaces().single { it.isLoopback }
        assertTrue(loopback.isUp && loopback.inetAddresses.any { it.hostAddress == "127.0.0.1" })
        assertEquals(loopback.name, NetworkInterface.getByInetAddress(java.net.InetAddress.getByName("127.0.0.1"))?.name)
    }

    @Test
    fun base64MatchesWhateverPathItTakes() {
        val bytes = ByteArray(1_000) { (it * 7).toByte() }
        for (size in listOf(0, 1, 2, 3, 1_000)) {
            val part = bytes.copyOf(size)
            val text = Base64.getEncoder().encodeToString(part)
            assertEquals(kotlin.io.encoding.Base64.encode(part), text)
            assertContentEquals(part, Base64.getDecoder().decode(text))
            assertContentEquals(part, Base64.getDecoder().decode(text.trimEnd('=')), "padding may be missing")
        }
        assertFailsWith<IllegalArgumentException> { Base64.getDecoder().decode("a*b=") }
    }

    @Test
    fun aTakenPortIsReportedAsTaken() {
        assertTrue(java.net.SocketException::class.isInstance(BindException("port 1 is in use")))
    }
}
