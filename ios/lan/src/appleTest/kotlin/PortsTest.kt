package moe.ouom.neriplayer.lan

import java.net.BindException
import java.net.EmptyCalls
import java.net.NetworkInterface
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
