package moe.ouom.neriplayer.platform.search.api.client

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QQMusicSearchApiTest {
    private val requests = CopyOnWriteArrayList<Request>()
    private val replies = ArrayDeque<Pair<Int, String>>()
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests += request
        val (code, body) = replies.removeFirst()
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(code).message("fixture").body(body.toResponseBody()).build()
    }.build()
    private val api = QQMusicSearchApi(client, retryBackoffMs = 0L)

    @After
    fun closeClient() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    @Test
    fun `search uses the web musicu identity and strips highlight markup`() = runTest {
        replies += 200 to musicu(
            """{"mid":"mid-1","name":"<em>Signal</em>","singer":[{"name":"A"},{"name":"B &amp; C"}],""" +
                """"album":{"mid":"alb","name":"Album"},"interval":185},""" +
                """{"mid":"","name":"dropped"},{"mid":"mid-2","title":"Title Only","singer":null,"album":null}"""
        )

        val songs = api.search("  Signal  ", page = 2)

        assertEquals(
            listOf(
                SongSearchInfo(
                    id = "mid-1",
                    songName = "Signal",
                    singer = "A/B & C",
                    duration = "3:05",
                    source = MusicPlatform.QQ_MUSIC,
                    albumName = "Album",
                    coverUrl = "https://y.qq.com/music/photo_new/T002R800x800M000alb.jpg"
                ),
                SongSearchInfo("mid-2", "Title Only", "", "0:00", MusicPlatform.QQ_MUSIC, null, null)
            ),
            songs
        )
        val request = requests.single()
        assertEquals("/cgi-bin/musicu.fcg", request.url.encodedPath)
        assertEquals("https://y.qq.com/", request.header("Referer"))
        assertEquals("https://y.qq.com", request.header("Origin"))
        assertTrue(request.header("User-Agent")!!.startsWith("Mozilla/5.0"))
        val data = JSONObject(request.url.queryParameter("data")!!)
        assertEquals("1003006", data.getJSONObject("comm").getString("cv"))
        val param = data.getJSONObject("req").getJSONObject("param")
        assertEquals(listOf("Signal", 0, 20, 2), listOf("query", "search_type", "num_per_page", "page_num").map(param::get))
    }

    @Test
    fun `search falls back to the legacy endpoint when musicu is empty or rejected`() = runTest {
        replies += 200 to musicu("")
        replies += 200 to legacy("""{"songmid":"mid-1","songname":"Signal","singer":[{"name":"A"}],"albummid":"alb","albumname":"Album","interval":59}""")
        replies += 200 to """{"code":0,"req":{"code":500003,"message":"denied"}}"""
        replies += 200 to legacy("""{"songmid":"mid-3","songname":"Fallback"}""")

        assertEquals(listOf("mid-1"), api.search("Signal", page = 0).map { it.id })
        assertEquals(listOf("Fallback" to ""), api.search("Signal", page = 1).map { it.songName to it.singer })
        val legacyUrl = requests[1].url
        assertEquals("/soso/fcgi-bin/client_search_cp", legacyUrl.encodedPath)
        assertEquals(listOf("json", "20", "1", "Signal", "1", "5381"), listOf("format", "n", "p", "w", "cr", "g_tk").map { legacyUrl.queryParameter(it) })
        assertEquals("https://y.qq.com/", requests[1].header("Referer"))
    }

    @Test
    fun `search reports no results only when a backend actually answered`() = runTest {
        replies += 200 to "<html>portal</html>"
        replies += 200 to """{"code":0,"data":{"song":{"list":[]}}}"""

        assertTrue(api.search("Signal", page = 1).isEmpty())
        assertTrue(api.search("   ", page = 1).isEmpty())
        assertEquals(2, requests.size)
    }

    @Test
    fun `responses without a song list are failures, not empty results`() {
        replies += 200 to """{"code":0,"req":{"code":0,"data":{"body":{}}}}"""
        replies += 200 to """{"code":0,"data":null}"""

        assertThrows(QQMusicResponseException::class.java) {
            runBlocking { api.search("Signal", page = 1) }
        }
        assertEquals(2, requests.size)
    }

    @Test
    fun `search surfaces a hijacked network instead of an empty list`() {
        replies += 200 to "<html>portal</html>"
        replies += 403 to "forbidden"

        val failure = assertThrows(QQMusicResponseException::class.java) {
            runBlocking { api.search("Signal", page = 1) }
        }

        // 协程调试模式会复制异常做栈恢复，原始异常在 cause 链末端
        val original = generateSequence<Throwable>(failure) { it.cause }.last()
        assertTrue(failure.message!!.contains("非 JSON"))
        assertEquals("HTTP 403", original.suppressed.single().message)
        assertEquals(2, requests.size)
    }

    @Test
    fun `transient failures are retried with backoff before falling back`() = runTest {
        replies += 503 to "busy"
        replies += 200 to musicu("""{"mid":"mid-1","name":"Signal"}""")

        assertEquals(listOf("mid-1"), api.search("Signal", page = 1).map { it.id })
        assertEquals(2, requests.size)
    }

    @Test
    fun `throttling stops the whole search`() {
        replies += 429 to "slow down"

        val failure = assertThrows(QQMusicHttpException::class.java) {
            runBlocking { api.search("Signal", page = 1) }
        }

        assertEquals(429, failure.statusCode)
        assertEquals(1, requests.size)
    }

    @Test
    fun `a payload without a business code is not an empty result`() {
        replies += 200 to "<html>portal</html>"
        replies += 200 to "{}"

        assertThrows(QQMusicResponseException::class.java) {
            runBlocking { api.search("Signal", page = 1) }
        }
        assertEquals(2, requests.size)
    }

    @Test
    fun `retries stop after the limit`() {
        repeat(6) { replies += 502 to "bad gateway" }

        val failure = assertThrows(QQMusicHttpException::class.java) {
            runBlocking { api.search("Signal", page = 1) }
        }

        assertEquals(502, failure.statusCode)
        assertEquals(6, requests.size)
    }

    @Test
    fun `song metadata converts the interval to milliseconds`() = runTest {
        replies += 200 to detail(interval = 180)
        replies += 200 to detail(interval = 0)

        val metadata = api.getSongMetadata("mid-1")

        assertEquals(180_000L, metadata.durationMs)
        assertEquals("Signal", metadata.details.songName)
        assertEquals("A/B", metadata.details.singer)
        assertEquals("Album", metadata.details.album)
        assertEquals("https://y.qq.com/music/photo_new/T002R800x800M000alb.jpg", metadata.details.coverUrl)
        assertNull(metadata.details.lyric)
        assertEquals(0L, api.getSongMetadata("mid-1").durationMs)
        assertTrue(requests.first().url.queryParameter("data")!!.contains(""""song_mid":"mid-1""""))
    }

    @Test
    fun `song metadata fails when the detail payload is missing`() {
        replies += 200 to """{"other":{}}"""
        replies += 200 to """{"songinfo":{"data":null}}"""
        replies += 200 to """{"songinfo":{"data":{"track_info":null}}}"""
        repeat(3) { replies += 500 to "busy" }

        assertEquals("响应中找不到 songinfo 字段", metadataFailure().message)
        assertEquals("找不到ID为 mid-1 的歌曲详情", metadataFailure().message)
        assertEquals("找不到ID为 mid-1 的歌曲详情", metadataFailure().message)
        assertEquals("HTTP 500", metadataFailure().message)
    }

    @Test
    fun `native lyrics decode both tracks or quietly give up`() = runTest {
        replies += 200 to """{"req":{"code":0,"data":{"lyric":"[00:01.00]hello","trans":"[00:01.00]你好"}}}"""
        replies += 200 to """{"req":{"code":0}}"""
        replies += 200 to """{"req":{"code":-1}}"""
        replies += 200 to "{}"
        replies += 200 to "<html>portal</html>"
        replies += 404 to "missing"

        assertEquals("[00:01.00]hello" to "[00:01.00]你好", api.getNativeLyrics("mid-1"))
        repeat(5) { assertEquals(null to null, api.getNativeLyrics("mid-1")) }
        assertEquals("https://y.qq.com/", requests.first().header("Referer"))
        assertEquals("json", requests.first().url.queryParameter("format"))
    }

    @Test
    fun `native song info combines details with lyrics`() = runTest {
        replies += 200 to detail(interval = 180)
        replies += 200 to """{"req":{"code":0,"data":{"lyric":"[00:01.00]hello"}}}"""

        val details = api.getSongInfo("mid-1")

        assertEquals("mid-1", details.id)
        assertEquals("[00:01.00]hello", details.lyric)
        assertNull(details.translatedLyric)
    }

    private fun metadataFailure(): IOException =
        assertThrows(IOException::class.java) { runBlocking { api.getSongMetadata("mid-1") } }

    private fun musicu(items: String) =
        """{"code":0,"req":{"code":0,"data":{"meta":{"sum":2},"body":{"item_song":[$items]}}}}"""

    private fun legacy(items: String) = """{"code":0,"data":{"song":{"list":[$items]}}}"""

    private fun detail(interval: Int) = """
        {"songinfo":{"data":{"track_info":{"mid":"mid-1","name":"Signal","singer":[{"name":"A"},{"name":"B"}],
        "album":{"name":"Album","mid":"alb"},"interval":$interval}}}}
    """.trimIndent()
}
