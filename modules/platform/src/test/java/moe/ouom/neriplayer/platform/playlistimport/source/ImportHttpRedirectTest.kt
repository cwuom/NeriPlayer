package moe.ouom.neriplayer.platform.playlistimport.source

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportHttpRedirectTest {
    private val requested = CopyOnWriteArrayList<String>()

    /** 地址 → 跳转目标；没列出来的地址返回 200 */
    private var redirects: Map<String, String> = emptyMap()
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requested += request.url.toString()
        val location = redirects[request.url.toString()]
        val builder = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("fixture")
        if (location != null) {
            builder.code(302).header("Location", location).body("".toResponseBody()).build()
        } else {
            builder.code(200).body("landing".toResponseBody()).build()
        }
    }.build()
    private val http = ImportHttp(client)

    @Test
    fun `a short link is followed hop by hop to the platform page`() = runTest {
        redirects = mapOf(
            "https://b23.tv/abc" to "https://www.bilibili.com/medialist/detail/ml123",
            "https://www.bilibili.com/medialist/detail/ml123" to "/medialist/play/ml123"
        )

        val page = http.fetch("https://b23.tv/abc")

        assertEquals("https://www.bilibili.com/medialist/play/ml123", page.finalUrl)
        assertEquals("landing", page.body)
        assertEquals(3, requested.size)
    }

    @Test
    fun `a hop to another site is refused before anything is sent there`() {
        redirects = mapOf("https://163cn.tv/abc" to "https://tracker.example/collect?from=163cn")

        val error = assertThrows(IOException::class.java) { runBlocking { http.fetch("https://163cn.tv/abc") } }

        assertTrue(error.message.orEmpty().contains("tracker.example"))
        assertEquals(listOf("https://163cn.tv/abc"), requested)
    }

    @Test
    fun `a first request outside the platforms is never sent`() {
        assertThrows(IOException::class.java) { runBlocking { http.get("https://notkugou.com/base/fcgi-bin/u?x=1") } }
        assertThrows(IOException::class.java) { runBlocking { http.postJson("http://192.168.1.1/admin", "{}") } }

        assertTrue(requested.isEmpty())
    }

    @Test
    fun `an endless redirect chain gives up`() {
        redirects = mapOf("https://t.kugou.com/a" to "https://t.kugou.com/a")

        assertThrows(IOException::class.java) { runBlocking { http.fetch("https://t.kugou.com/a") } }
        assertTrue(requested.size <= 6)
    }
}
