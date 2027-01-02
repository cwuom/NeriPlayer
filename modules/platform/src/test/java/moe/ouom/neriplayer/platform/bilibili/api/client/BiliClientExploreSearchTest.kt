package moe.ouom.neriplayer.platform.bilibili.api.client

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import moe.ouom.neriplayer.data.model.bilibili.uploader.UploaderProfile
import moe.ouom.neriplayer.platform.bilibili.api.auth.BiliCookieSource
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BiliClientExploreSearchTest {

    @Test
    fun musicUsesMusicRegionAndVideoUsesAllRegions() = biliClientTest(
        route = { request ->
            json(
                """
                {"code":0,"data":{"page":2,"numPages":3,"result":[
                  {"type":"video","aid":170001,"title":"<em>Mili</em> &amp; Co","author":"<em>UP</em>","play":31000,"video_review":2},
                  {"type":"video","aid":0,"title":"missing identity"},
                  {"type":"video","aid":9,"title":null}
                ]}}
                """.trimIndent()
            ).takeIf { request.url.encodedPath == SEARCH_PATH }
        }
    ) { http, client ->
        val music = client.searchMusicVideos("Mili", 2)
        val video = client.searchVideos("Mili", 2)
        val requests = http.requestsTo(SEARCH_PATH)

        assertEquals(listOf("3", "0"), requests.map { it.url.queryParameter("tids") })
        assertTrue(requests.all { it.url.queryParameter("search_type") == "video" })
        assertTrue(requests.all { it.url.queryParameter("page") == "2" })
        assertEquals(2, music.page)
        assertEquals(3, music.numPages)
        val song = music.items.single()
        assertEquals("Mili & Co", song.titlePlain)
        assertEquals("UP", song.author)
        assertEquals("BV17x411w7KC", song.bvid)
        assertEquals(31000L, song.play)
        assertEquals(2L, song.danmaku)
        assertEquals(music, video)
    }

    /** 第几个请求卡住都一样：设备指纹、签名用的密钥，还有搜索本身 */
    @Test(timeout = 20_000L)
    fun aSearchNobodyWaitsForIsHungUp() {
        for (path in listOf(FINGERPRINT_PATH, NAV_PATH, SEARCH_PATH)) {
            val stuck = CompletableDeferred<Call>()
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                if (chain.request().url.encodedPath == path) {
                    stuck.complete(chain.call())
                    while (!chain.call().isCanceled()) Thread.sleep(5L)
                    throw IOException("Canceled")
                }
                val body = if (chain.request().url.encodedPath == NAV_PATH) wbiNavResponse() else """{"code":0,"data":{"b_3":"device"}}"""
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body.toResponseBody()).build()
            }.build()
            val client = BiliClient(BiliCookieSource { emptyMap() }, http)

            val finished = runBlocking {
                val search = launch(Dispatchers.Default) { client.searchMusicVideos("纸船") }
                val call = stuck.await()
                search.cancel()
                // 没断开的话请求会一直占着线程，这里替它断开，测试才能结束
                (withTimeoutOrNull(2_000L) { search.join() } != null).also { call.cancel() }
            }

            assertTrue("$path keeps the search waiting", finished)
        }
    }

    @Test
    fun uploaderSearchMapsAccountIdentityAndHonorsLastPage() = biliClientTest(
        route = { request ->
            json(
                """
                {"code":0,"data":{"page":2,"numPages":2,"result":[
                  {"type":"bili_user","mid":9876543210,"uname":"<em class='keyword'>Mili</em> &amp; Co",
                   "upic":"//i0.hdslb.com/face.jpg","usign":"I <3 &lt;music&gt; &#39;live&#39; &amp;lt;"},
                  {"type":"bili_user","mid":0,"uname":"invalid"},
                  {"type":"bili_user","mid":12,"uname":null},
                  {"type":"video","mid":15,"uname":"not an account result"},null
                ]}}
                """.trimIndent()
            ).takeIf { request.url.encodedPath == SEARCH_PATH }
        }
    ) { http, client ->
        val page = client.searchUploaders("Mili", 2)
        val url = http.requestsTo(SEARCH_PATH).single().url

        assertEquals("bili_user", url.queryParameter("search_type"))
        assertEquals("Mili", url.queryParameter("keyword"))
        assertEquals("2", url.queryParameter("page"))
        assertNull(url.queryParameter("tids"))
        assertEquals(2, page.page)
        assertEquals(2, page.numPages)
        assertEquals(
            listOf(
                UploaderProfile(
                    mid = 9876543210L,
                    name = "Mili & Co",
                    faceUrl = "https://i0.hdslb.com/face.jpg",
                    sign = "I <3 <music> 'live' &lt;",
                    topPhotoUrl = ""
                )
            ),
            page.items
        )
    }

    @Test
    fun serviceErrorsRemainErrorsAcrossAllCategories() = biliClientTest(
        route = { request ->
            json("""{"code":-412,"message":"blocked"}""").takeIf { request.url.encodedPath == SEARCH_PATH }
        }
    ) { _, client ->
        val errors = listOf(
            runCatching { client.searchMusicVideos("test") }.exceptionOrNull(),
            runCatching { client.searchVideos("test") }.exceptionOrNull(),
            runCatching { client.searchUploaders("test") }.exceptionOrNull()
        )
        assertTrue(errors.all { it is IOException && it.message.orEmpty().contains("-412") })
    }

    private companion object {
        const val SEARCH_PATH = "/x/web-interface/wbi/search/type"
        const val FINGERPRINT_PATH = "/x/frontend/finger/spi"
    }
}
