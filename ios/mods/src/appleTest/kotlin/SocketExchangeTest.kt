
package okhttp3

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

    /** 刚连上、还没有发出请求时就不要了 */
    @Test
    fun cancellingBeforeAnythingIsSentIsAnOrdinaryFailure() {
        server.enqueue(MockResponse(body = "never asked for"))
        lateinit var call: Call
        val hasty = OkHttpClient.Builder().addNetworkInterceptor { chain ->
            call.cancel()
            chain.proceed(chain.request())
        }.build()
        call = hasty.newCall(Request.Builder().url(server.url("/")).build())
        assertFailsWith<IOException> { call.execute() }
    }

    @Test
    fun aConnectionTheServerClosedIsReplaced() {
        server.enqueue(MockResponse.Builder().addHeader("Connection", "close").body("one").build())
        server.enqueue(MockResponse(body = "two"))
        assertEquals("one", get().use { it.body.string() })
        assertEquals("two", get().use { it.body.string() })
        assertEquals(2, peers.toSet().size)
    }

    /** 一个字节一个字节地拖着不给完，也要到点就断 */
    @Test
    fun theTimeLimitCoversTheBody() {
        val slow = client.newBuilder().callTimeout(600, TimeUnit.MILLISECONDS).build()
        repeat(2) { server.enqueue(MockResponse.Builder().body("x".repeat(100)).throttleBody(1, 100, TimeUnit.MILLISECONDS).build()) }
        val request = Request.Builder().url(server.url("/")).build()
        assertFailsWith<SocketTimeoutException> { slow.newCall(request).execute().use { it.body.string() } }
        assertIs<SocketTimeoutException>(slow.answer(request) { it.body.string() }.exceptionOrNull())
    }

    /** 直连、装了应用拦截器都不能让请求绕过检查地址的那一步 */
    @Test
    fun aClientThatChecksAddressesNeverLeavesTheSockets() {
        val seen = ArrayList<String>()
        val direct = client.newBuilder().proxy(Proxy.NO_PROXY).addInterceptor { chain -> chain.proceed(chain.request()).also { seen += "outer" } }.build()
        server.enqueue(MockResponse(body = "checked"))
        assertEquals("checked", direct.newCall(Request.Builder().url(server.url("/")).build()).execute().use { it.body.string() })
        assertEquals(listOf("outer"), seen)
        assertEquals(1, peers.size)
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("proxy.example.com", 8080))
        assertFailsWith<IllegalArgumentException> { OkHttpClient.Builder().proxy(proxy) }
    }

    /** 只装应用拦截器的仍走系统网络栈，两种调用方式都要经过它 */
    @Test
    fun anInterceptorWithoutAddressChecksWrapsTheSystemStack() {
        var asked = 0
        val system = OkHttpClient.Builder().addInterceptor { chain ->
            asked++
            chain.proceed(chain.request().newBuilder().header("X-Asked", "$asked").build()).newBuilder().header("X-Seen", "yes").build()
        }.build()
        repeat(2) { server.enqueue(MockResponse(body = "plain")) }
        val request = Request.Builder().url(server.url("/")).build()
        system.newCall(request).execute().use { assertEquals("yes" to "plain", it.header("X-Seen") to it.body.string()) }
        assertEquals("yesplain", system.answer(request) { it.header("X-Seen") + it.body.string() }.getOrThrow())
        assertEquals(listOf<String?>("1", "2"), List(2) { server.takeRequest().headers["X-Asked"] })
        assertEquals(0, peers.size)
    }

    private fun <T> OkHttpClient.answer(request: Request, read: (Response) -> T): Result<T> = runBlocking {
        val answer = CompletableDeferred<Result<T>>()
        newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { answer.complete(Result.failure(e)) }
            override fun onResponse(call: Call, response: Response) { answer.complete(runCatching { read(response) }) }
        })
        withTimeout(10_000) { answer.await() }
    }

    @Test
    fun headersCannotSmuggleASecondRequest() {
        assertFailsWith<IllegalArgumentException> { get { header("X-Note", "a\r\nHost: other.example.com") } }
        assertFailsWith<IllegalArgumentException> { get { header("X\r\nHost", "a") } }
        assertEquals(0, server.requestCount)
    }
}
