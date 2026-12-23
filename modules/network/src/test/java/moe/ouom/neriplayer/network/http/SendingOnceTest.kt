package moe.ouom.neriplayer.network.http

import java.io.IOException
import java.net.InetAddress
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class SendingOnceTest {
    private val server = MockWebServer()
    private val client = OkHttpClient()

    @Before
    fun setUp() = server.start(InetAddress.getByName("127.0.0.1"), 0)

    @After
    fun tearDown() = server.close()

    private fun post(client: OkHttpClient): Int =
        client.newCall(Request.Builder().url(server.url("/write")).post("songs".toRequestBody()).build()).execute().use { it.code }

    private fun busyThenFine() {
        server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())
        server.enqueue(MockResponse.Builder().code(200).build())
    }

    @Test
    fun `a busy server is not asked again on its own`() {
        busyThenFine()
        assertEquals("this is what the usual client does", 200, post(client))
        assertEquals(2, server.requestCount)
        server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())
        assertEquals(503, post(client.sendingOnce()))
        assertEquals(3, server.requestCount)
        assertEquals("songs", server.run { repeat(2) { takeRequest() }; takeRequest() }.body?.utf8())
    }

    @Test
    fun `a write is not carried over to another address`() {
        server.enqueue(MockResponse.Builder().code(307).addHeader("Location", "/elsewhere").build())
        assertEquals(307, post(client.sendingOnce()))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a write that got no answer is not sent again`() {
        val once = client.sendingOnce()
        server.enqueue(MockResponse.Builder().code(200).build())
        assertEquals(200, post(once))
        // 连接是之前留下来的，平时的客户端会换一个连接再发一遍
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
        server.enqueue(MockResponse.Builder().code(200).build())
        assertThrows(IOException::class.java) { post(once) }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `a request without a body passes through`() {
        server.enqueue(MockResponse.Builder().code(200).build())
        assertEquals(200, client.sendingOnce().newCall(Request.Builder().url(server.url("/read")).build()).execute().use { it.code })
    }
}
