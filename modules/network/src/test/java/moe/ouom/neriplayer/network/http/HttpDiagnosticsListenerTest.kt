package moe.ouom.neriplayer.network.http

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import moe.ouom.neriplayer.common.logging.NPLogger
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class HttpDiagnosticsListenerTest {
    private val server = MockWebServer()
    private val client = OkHttpClient.Builder()
        .logHttpDiagnostics("unit-${System.nanoTime()}")
        .proxy(Proxy.NO_PROXY)
        .retryOnConnectionFailure(false)
        .readTimeout(2, TimeUnit.SECONDS)
        .build()

    @Before fun startServer() = server.start()

    @After fun stopServer() = server.close()

    @Test
    fun `a finished request logs status timing and size without query values`() {
        server.enqueue(MockResponse.Builder().body("hello").setHeader("Content-Type", "application/json; charset=utf-8").build())

        get("/weapi/song/url?ids=1974443814&MUSIC_U=secretvalue")

        val line = lastLine("/url?")
        assertTrue(line, line.contains(" D/"))
        assertTrue(line, line.contains("GET http://"))
        assertTrue(line, line.contains("/…/url?MUSIC_U,ids") || line.contains("/…/url?ids,MUSIC_U"))
        assertTrue(line, line.contains("-> 200 application/json"))
        assertTrue(line, line.contains("received=5"))
        assertFalse(line, line.contains("1974443814"))
        assertFalse(line, line.contains("secretvalue"))
    }

    @Test
    fun `http errors and broken connections are warnings with a reason`() {
        server.enqueue(MockResponse.Builder().code(403).build())
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())

        get("/denied")
        assertThrows(IOException::class.java) { get("/broken") }

        assertTrue(lastLine("/denied"), lastLine("/denied").contains(" W/") && lastLine("/denied").contains("-> 403"))
        val broken = lastLine("/broken")
        assertTrue(broken, broken.contains(" W/") && broken.contains("-> no response") && broken.contains("error="))
    }

    @Test
    fun `quick images stay out of the log`() {
        server.enqueue(MockResponse.Builder().body("png").setHeader("Content-Type", "image/png").build())

        get("/cover-art.png")

        assertFalse(NPLogger.recentLogs().contains("/cover-art.png"))
    }

    @Test
    fun `parallel connection attempts keep their own timing`() {
        var now = 0L
        val request = Request.Builder().url("https://music.example.com/song").build()
        val call = client.newCall(request)
        val listener = HttpDiagnosticsListener("race", request, nowMs = { now })
        val first = InetSocketAddress.createUnresolved("192.0.2.1", 443)
        val second = InetSocketAddress.createUnresolved("192.0.2.2", 443)

        listener.connectStart(call, first, Proxy.NO_PROXY)
        now = 250
        listener.connectStart(call, second, Proxy.NO_PROXY)
        now = 300
        listener.secureConnectStart(call)
        now = 340
        listener.secureConnectEnd(call, null)
        listener.connectEnd(call, first, Proxy.NO_PROXY, Protocol.HTTP_2)

        val summary = listener.summary(totalMs = 400)
        assertTrue(summary, summary.contains("connectMs=300, tlsMs=40"))
    }

    @Test
    fun `a plain connection after a redirect is not charged for the earlier handshake`() {
        var now = 0L
        val request = Request.Builder().url("https://music.example.com/song").build()
        val call = client.newCall(request)
        val listener = HttpDiagnosticsListener("redirect", request, nowMs = { now })
        val secure = InetSocketAddress.createUnresolved("192.0.2.1", 443)
        val plain = InetSocketAddress.createUnresolved("192.0.2.1", 80)

        listener.connectStart(call, secure, Proxy.NO_PROXY)
        now = 20
        listener.secureConnectStart(call)
        now = 60
        listener.secureConnectEnd(call, null)
        listener.connectEnd(call, secure, Proxy.NO_PROXY, Protocol.HTTP_2)
        now = 100
        listener.connectStart(call, plain, Proxy.NO_PROXY)
        now = 110
        listener.connectEnd(call, plain, Proxy.NO_PROXY, Protocol.HTTP_1_1)

        val summary = listener.summary(totalMs = 120)
        assertTrue(summary, summary.contains("connectMs=10"))
        assertFalse(summary, summary.contains("tlsMs"))
    }

    @Test
    fun `public platform addresses keep the whole endpoint`() {
        assertEquals(
            "https://music.163.com/weapi/song/enhance/player/url?csrf_token",
            describe("https://music.163.com/weapi/song/enhance/player/url?csrf_token=secret")
        )
        assertEquals(
            "https://rr1.googlevideo.com/videoplayback/<64 chars>?sig,itag",
            describe("https://rr1.googlevideo.com/videoplayback/${"a".repeat(64)}?sig=secret&itag=251")
        )
    }

    @Test
    fun `private servers only show a method or file name`() {
        assertEquals(
            "https://music.example.com:4533/…/getAlbumList2.view?u,t",
            describe("https://user:pass@music.example.com:4533/alice/rest/getAlbumList2.view?u=alice&t=abc")
        )
        assertEquals("https://dav.example.com/…/…", describe("https://dav.example.com/s/Xk29fQ7a"))
        assertEquals("https://dns.example.com/…", "https://dns.example.com/abcdef".toHttpUrl().forDiagnostics(showPath = false))
        assertEquals("https://not163.com/…", describe("https://not163.com/a1b2c3"))
    }

    private fun describe(url: String): String = url.toHttpUrl().forDiagnostics()

    private fun get(path: String) {
        client.newCall(Request.Builder().url(server.url(path)).build()).execute().use { it.body.string() }
    }

    private fun lastLine(path: String): String =
        NPLogger.recentLogs().lineSequence().last { it.contains("[unit-") && it.contains(path) }
}
