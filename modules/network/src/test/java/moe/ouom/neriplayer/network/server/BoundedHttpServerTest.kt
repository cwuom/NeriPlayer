package moe.ouom.neriplayer.network.server

import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundedHttpServerTest {
    private val release = CountDownLatch(1)
    private val opened = ArrayList<Server>()
    private val clients = ArrayList<Socket>()

    private inner class Server(deadline: Long, private val more: Long? = null, private val welcome: Boolean = true) :
        BoundedHttpServer("127.0.0.1", 0, 2, deadline, "test") {
        val entered = CountDownLatch(2)

        override fun accepts(socket: Socket) = welcome

        override fun serve(session: IHTTPSession): Response {
            if (session.uri == "/wait") {
                more?.let(::allow)
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            return newFixedLengthResponse("ok").apply { closeConnection(true) }
        }
    }

    private fun open(deadline: Long = 5_000, more: Long? = null, welcome: Boolean = true) =
        Server(deadline, more, welcome).also { it.start(5_000, true); opened += it }

    @After
    fun close() {
        release.countDown()
        clients.forEach(Socket::close)
        opened.forEach(Server::stop)
    }

    private fun Server.connect(request: String) = Socket("127.0.0.1", listeningPort).apply {
        clients += this
        soTimeout = 5_000
        getOutputStream().write(request.toByteArray())
    }

    /** 被直接断开时读到空 */
    private fun Socket.answer(): String = use {
        try {
            it.getInputStream().readBytes().decodeToString().lineSequence().first()
        } catch (_: SocketException) {
            ""
        }
    }

    @Test
    fun tooManyConnectionsAreToldToComeBack() {
        val server = open()
        val waiting = List(2) { server.connect("GET /wait HTTP/1.1\r\n\r\n") }
        assertTrue(server.entered.await(5, TimeUnit.SECONDS))
        assertEquals("HTTP/1.1 503 Service Unavailable", server.connect("").answer())
        release.countDown()
        waiting.forEach { assertEquals("HTTP/1.1 200 OK", it.answer().trim()) }
        assertEquals("HTTP/1.1 200 OK", server.connect("GET / HTTP/1.1\r\n\r\n").answer().trim())
    }

    @Test
    fun aConnectionThatNeverFinishesIsClosed() {
        val server = open(deadline = 200)
        val begin = System.nanoTime()
        assertEquals("", server.connect("GET / HTTP/1.1\r\nX-Slow:").answer().substringAfter("HTTP/1.1 200", ""))
        val waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin)
        assertTrue("the server closed it after $waited ms, before anybody gave up", waited < 4_000)
        assertEquals("HTTP/1.1 200 OK", server.connect("GET / HTTP/1.1\r\n\r\n").answer().trim())
    }

    @Test
    fun aServerCanGiveOneConnectionMoreTime() {
        val server = open(deadline = 300, more = 5_000)
        val waiting = server.connect("GET /wait HTTP/1.1\r\n\r\n")
        Thread.sleep(600)
        release.countDown()
        assertEquals("HTTP/1.1 200 OK", waiting.answer().trim())
    }

    @Test
    fun anUnwelcomeConnectionGetsNoAnswer() {
        assertEquals("", open(welcome = false).connect("GET / HTTP/1.1\r\n\r\n").answer())
    }

    @Test
    fun stoppingClosesWhatIsStillOpen() {
        val server = open()
        val waiting = server.connect("GET /wait HTTP/1.1\r\n\r\n")
        server.connect("GET /wait HTTP/1.1\r\n\r\n")
        assertTrue(server.entered.await(5, TimeUnit.SECONDS))
        server.stop()
        assertEquals("", waiting.answer())
    }
}
