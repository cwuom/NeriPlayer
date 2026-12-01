package moe.ouom.neriplayer.platform.bilibili.api.client

import java.io.IOException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.bilibili.collection.BiliWatchLaterItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BiliClientWatchLaterTest {
    @Test
    fun `watch later pages follow the account count and keep only playable videos`() = biliClientTest(
        route = { request ->
            if (request.url.encodedPath != WATCH_LATER_PATH) {
                null
            } else when (request.url.queryParameter("pn")) {
                "1" -> json(page(count = 23, items = (1L..18L).map(::video) + PGC + PUGV))
                "2" -> json(page(count = 23, items = listOf(video(19L), video(1L), INVALID, video(20L, pic = "//i0.hdslb.com/c.jpg"))))
                else -> null
            }
        }
    ) { http, client ->
        val result = client.getAllWatchLaterItemsResult()

        assertTrue(result.isComplete)
        assertEquals((1L..20L).toList(), result.items.map { it.aid })
        assertEquals(
            BiliWatchLaterItem(1L, "BV1", "Video 1", "https://i0.hdslb.com/1.jpg", 61, 7L, "Up 1"),
            result.items.first()
        )
        assertEquals("https://i0.hdslb.com/c.jpg", result.items.last().coverUrl)
        val requests = http.requestsTo(WATCH_LATER_PATH)
        assertEquals(listOf("1", "2"), requests.map { it.url.queryParameter("pn") })
        val first = requests.first()
        assertEquals("20", first.url.queryParameter("ps"))
        assertEquals("0", first.url.queryParameter("viewed"))
        assertEquals(expectedWbiSignature(first), first.url.queryParameter("w_rid"))
    }

    @Test
    fun `a failed later page is reported as missing instead of a shorter list`() = biliClientTest(
        route = { request ->
            if (request.url.encodedPath != WATCH_LATER_PATH) {
                null
            } else when (request.url.queryParameter("pn")) {
                "1" -> json(page(count = 41, items = (1L..20L).map(::video)))
                "2" -> BiliTestReply("<html>risk control</html>", code = 412)
                else -> json(page(count = 41, items = listOf(video(41L))))
            }
        }
    ) { _, client ->
        val result = client.getAllWatchLaterItemsResult()

        assertEquals(1, result.missingPages)
        assertEquals((1L..20L).toList() + 41L, result.items.map { it.aid })
    }

    @Test
    fun `an api rejection such as a signed out account surfaces as an error`() = biliClientTest(
        route = { request ->
            json("""{"code":-101,"message":"账号未登录"}""").takeIf { request.url.encodedPath == WATCH_LATER_PATH }
        }
    ) { _, client ->
        val error = assertThrows(IOException::class.java) {
            runBlocking { client.getAllWatchLaterItemsResult() }
        }
        assertTrue(error.message.orEmpty().contains("code=-101"))
    }

    private companion object {
        const val WATCH_LATER_PATH = "/x/v2/history/toview/web"
        const val PGC = """{"aid":900,"bvid":"BV900","title":"番剧","is_pgc":true,"pic":"","duration":1400}"""
        const val PUGV = """{"aid":901,"bvid":"BV901","title":"课堂","is_pugv":true,"pic":"","duration":1400}"""
        const val INVALID = """{"aid":0,"bvid":"","title":"已失效视频"}"""

        fun video(aid: Long, pic: String = "http://i0.hdslb.com/$aid.jpg") =
            """{"aid":$aid,"bvid":"BV$aid","title":"Video $aid","pic":"$pic","duration":${60 + aid},"owner":{"mid":${6 + aid},"name":"Up $aid"}}"""

        fun page(count: Int, items: List<String>) =
            """{"code":0,"data":{"count":$count,"list":[${items.joinToString(",")}]}}"""
    }
}
