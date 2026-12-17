package moe.ouom.neriplayer.platform.youtube.api.transport

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubePageRedirectsTest {
    private val requests = mutableListOf<Request>()
    private val page = Request.Builder()
        .url("https://music.youtube.com/")
        .header("Cookie", "SID=login; OLD=1")
        .build()

    @Test
    fun `cookies set by a redirect reach the next YouTube hop`() {
        val client = client { request ->
            if ("PASS=ok" in request.header("Cookie").orEmpty()) {
                reply(request, 200)
            } else {
                reply(request, 302, "/?again=1", "PASS=ok; Domain=.youtube.com; Path=/; Secure", "OLD=; Domain=.youtube.com; Max-Age=0")
            }
        }

        assertEquals("200", client.executeYouTubePage(page) { it.code.toString() })
        assertEquals("SID=login; PASS=ok", requests.last().header("Cookie"))
        assertEquals("https://music.youtube.com/?again=1", requests.last().url.toString())
    }

    @Test
    fun `YouTube cookies stay off other sites and return afterwards`() = runTest {
        val client = client { request ->
            when {
                request.url.host == "accounts.google.com" -> reply(request, 302, "https://www.youtube.com/", "SID=google")
                request.url.host == "www.youtube.com" -> reply(request, 200)
                else -> reply(request, 302, "https://accounts.google.com/login")
            }
        }

        assertEquals("200", client.awaitYouTubePage(page) { it.code.toString() })
        assertNull(requests[1].header("Cookie"))
        assertEquals("SID=login; OLD=1", requests[2].header("Cookie"))
    }

    @Test
    fun `a loop or a downgrade stops early`() {
        val loop = client { reply(it, 302, it.url.toString()) }
        assertThrows(YouTubePageRedirectException::class.java) { loop.executeYouTubePage(page) { "" } }
        assertEquals(6, requests.size)

        requests.clear()
        val downgrade = client { reply(it, 302, "http://music.youtube.com/") }
        assertThrows(YouTubePageRedirectException::class.java) { downgrade.executeYouTubePage(page) { "" } }
        assertEquals(1, requests.size)
    }

    @Test
    fun `a redirect without a target is handed to the reader`() {
        val client = client { reply(it, 302) }
        assertTrue(client.executeYouTubePage(page) { it.code.toString() } == "302")
    }

    private fun client(route: (Request) -> Response) = OkHttpClient.Builder().addInterceptor { chain ->
        requests += chain.request()
        route(chain.request())
    }.build()

    private fun reply(request: Request, code: Int, location: String? = null, vararg cookies: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("test")
            .apply {
                location?.let { header("Location", it) }
                cookies.forEach { addHeader("Set-Cookie", it) }
            }
            .body("".toResponseBody())
            .build()
}
