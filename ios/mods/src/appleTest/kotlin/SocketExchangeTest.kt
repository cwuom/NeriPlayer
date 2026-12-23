
package okhttp3

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import okio.GzipSink
import okio.buffer

/** 带拦截器的请求不经过系统的网络会话，协议里的每一样都是自己收发的 */
class SocketExchangeTest {
    private val server = MockWebServer()
    private val peers = ArrayList<Connection?>()
    private val client = OkHttpClient.Builder().addNetworkInterceptor { chain ->
        peers += chain.connection()
        chain.proceed(chain.request())
    }.build()

    @BeforeTest
    fun start() = server.start()

    @AfterTest
    fun stop() = server.close()

    private fun get(path: String = "/", change: Request.Builder.() -> Unit = {}): Response =
        client.newCall(Request.Builder().url(server.url(path)).apply(change).build()).execute()

    @Test
    fun chunkedAnswersAreJoinedAndTheConnectionIsUsedAgain() {
        val text = "分块的内容".repeat(2_000)
        repeat(3) {
            server.enqueue(MockResponse.Builder().chunkedBody(text, 777).build())
            assertEquals(text, get().use { it.body.string() })
        }
        assertEquals(1, peers.toSet().size)
    }

    @Test
    fun compressedAnswersAreUnpackedOnlyWhenTheCallerDidNotAsk() {
        val packed = Buffer().also { target -> GzipSink(target).buffer().writeUtf8("compressed").close() }
        repeat(2) { server.enqueue(MockResponse.Builder().addHeader("Content-Encoding", "gzip").body(packed.copy()).build()) }
        get().use {
            assertEquals("compressed", it.body.string())
            assertEquals(null, it.header("Content-Encoding"))
        }
        assertEquals("gzip", server.takeRequest().headers["Accept-Encoding"])
        get { header("Accept-Encoding", "gzip") }.use {
            assertEquals(packed.readByteString(), it.body.byteStream().readBytes().let { bytes -> Buffer().write(bytes).readByteString() })
        }
    }

    @Test
    fun anAbandonedAnswerIsNeverMixedIntoTheNextOne() {
        server.enqueue(MockResponse(body = "x".repeat(500_000)))
        server.enqueue(MockResponse(body = "second"))
        get().close()
        assertEquals("second", get().use { it.body.string() })
        assertEquals(2, peers.toSet().size)
    }

    @Test
    fun aConnectionTheServerClosedIsReplaced() {
        server.enqueue(MockResponse.Builder().addHeader("Connection", "close").body("one").build())
        server.enqueue(MockResponse(body = "two"))
        assertEquals("one", get().use { it.body.string() })
        assertEquals("two", get().use { it.body.string() })
        assertEquals(2, peers.toSet().size)
    }

    @Test
    fun headersCannotSmuggleASecondRequest() {
        assertFailsWith<IllegalArgumentException> { get { header("X-Note", "a\r\nHost: other.example.com") } }
        assertFailsWith<IllegalArgumentException> { get { header("X\r\nHost", "a") } }
        assertEquals(0, server.requestCount)
    }
}
