package moe.ouom.neriplayer.network.http

import java.net.InetAddress
import java.util.concurrent.TimeUnit
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import moe.ouom.neriplayer.network.http.RedirectTargetReuseInterceptor.FreshRedirectRoute
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class RedirectTargetReuseInterceptorTest {
    private val origin = MockWebServer()
    private val target = MockWebServer()
    private var nowMs = 1_000L

    @Before
    fun setUp() {
        origin.start(LOOPBACK, 0)
        target.start(LOOPBACK, 0)
    }

    @After
    fun tearDown() {
        origin.close()
        target.close()
    }

    @Test
    fun `later ranges go straight to the learned redirect target`() {
        enqueueRedirect()
        repeat(3) { target.enqueue(partial()) }
        val client = client()

        listOf("bytes=0-3", "bytes=4-7", "bytes=8-11").forEach { range ->
            client.newCall(mediaRequest(range)).execute().use { assertEquals(206, it.code) }
        }

        assertEquals(1, origin.requestCount)
        assertEquals(3, target.requestCount)
        target.takeRequest()
        assertEquals("bytes=4-7", target.takeRequest().headers["Range"])
        assertEquals("bytes=8-11", target.takeRequest().headers["Range"])
    }

    @Test
    fun `failed target is forgotten and the original address is asked again`() {
        enqueueRedirect()
        target.enqueue(partial())
        target.enqueue(MockResponse.Builder().code(403).build())
        enqueueRedirect()
        target.enqueue(partial())
        target.enqueue(partial())
        val client = client()

        repeat(3) { client.newCall(mediaRequest("bytes=0-3")).execute().use { assertEquals(206, it.code) } }

        // 第二次先打目标拿到 403，回原地址重新跳转；第三次又直接走目标
        assertEquals(2, origin.requestCount)
        assertEquals(4, target.requestCount)
    }

    @Test
    fun `stale targets and unrelated addresses always use the original address`() {
        enqueueRedirect()
        target.enqueue(partial())
        enqueueRedirect()
        target.enqueue(partial())
        val client = client()

        client.newCall(mediaRequest("bytes=0-3")).execute().close()
        nowMs += 10L * 60L * 1000L
        client.newCall(mediaRequest("bytes=0-3")).execute().close()
        assertEquals(2, origin.requestCount)

        enqueueRedirect(path = "/other")
        target.enqueue(partial())
        enqueueRedirect(path = "/other")
        target.enqueue(partial())
        repeat(2) {
            client.newCall(
                Request.Builder().url(origin.url("/other")).header("Range", "bytes=0-3").build()
            ).execute().close()
        }
        assertEquals(4, origin.requestCount)
    }

    @Test
    fun `a request without a range asks the original address and keeps the learned target`() {
        enqueueRedirect()
        target.enqueue(partial())
        enqueueRedirect()
        target.enqueue(MockResponse.Builder().code(200).body("data").build())
        target.enqueue(partial())
        val client = client()

        client.newCall(mediaRequest("bytes=0-3")).execute().close()
        client.newCall(Request.Builder().url(origin.url("/videoplayback?id=track&lmt=1")).build())
            .execute().use { assertEquals(200, it.code) }
        client.newCall(mediaRequest("bytes=4-7")).execute().use { assertEquals(206, it.code) }

        assertEquals(2, origin.requestCount)
        assertEquals(3, target.requestCount)
    }

    @Test
    fun `redirect target outside the reusable addresses is never called directly`() {
        repeat(2) {
            enqueueRedirect(path = "/elsewhere")
            target.enqueue(partial())
        }
        val client = client()

        repeat(2) { client.newCall(mediaRequest("bytes=0-3")).execute().use { assertEquals(206, it.code) } }

        assertEquals(2, origin.requestCount)
        assertEquals(2, target.requestCount)
    }

    @Test
    fun `a fresh route request asks the original address and leaves the learned target alone`() {
        enqueueRedirect()
        target.enqueue(partial())
        enqueueRedirect()
        target.enqueue(partial())
        target.enqueue(partial())
        val client = client()

        client.newCall(mediaRequest("bytes=0-3")).execute().close()
        val freshRoute = mediaRequest("bytes=4-7").newBuilder()
            .tag(FreshRedirectRoute::class.java, FreshRedirectRoute)
            .build()
        client.newCall(freshRoute).execute().use { assertEquals(206, it.code) }
        client.newCall(mediaRequest("bytes=8-11")).execute().close()

        // 对冲那次重新经过跳转，之后的普通请求仍直发原来记住的目标
        assertEquals(2, origin.requestCount)
        assertEquals(3, target.requestCount)
    }

    private fun client(): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(
            RedirectTargetReuseInterceptor(
                shouldReuse = { url -> url.encodedPath == "/videoplayback" },
                nowMs = { nowMs }
            )
        )
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    private fun mediaRequest(range: String): Request = Request.Builder()
        .url(origin.url("/videoplayback?id=track&lmt=1"))
        .header("Range", range)
        .build()

    private fun enqueueRedirect(path: String = "/videoplayback") {
        origin.enqueue(
            MockResponse.Builder()
                .code(302)
                .setHeader("Location", target.url("$path?id=track&lmt=1&cms_redirect=yes").toString())
                .build()
        )
    }

    private fun partial(): MockResponse = MockResponse.Builder()
        .code(206)
        .setHeader("Content-Range", "bytes 0-3/12")
        .body("data")
        .build()

    private companion object {
        val LOOPBACK: InetAddress = InetAddress.getByAddress("127.0.0.1", byteArrayOf(127, 0, 0, 1))
    }
}
