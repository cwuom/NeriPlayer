package moe.ouom.neriplayer.platform.playlistimport.source

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportSourceRequestsTest {
    private val requests = CopyOnWriteArrayList<Request>()
    private var responder: (Request) -> Pair<Int, String> = { 200 to "{}" }
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests += request
        val (code, body) = responder(request)
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(code).message("fixture").body(body.toResponseBody()).build()
    }.build()
    private val http = ImportHttp(client)

    private fun Request.bodyText(): String = Buffer().also { body?.writeTo(it) }.readUtf8()

    @Test
    fun `qq playlist request carries the referer the endpoint insists on`() = runTest {
        responder = {
            200 to """{"code":0,"cdlist":[{"dissname":"华语","songnum":1,"songlist":[{"name":"晴天","singer":[{"name":"周杰伦"}]}]}]}"""
        }
        val playlist = QQImportSource(http).playlist(7256912512L)!!

        assertEquals("华语", playlist.name)
        assertEquals("https://y.qq.com/", requests.single().header("Referer"))
        assertEquals("7256912512", requests.single().url.queryParameter("disstid"))
        assertTrue(!requests.single().header("User-Agent").isNullOrBlank())
    }

    @Test
    fun `http errors surface as io exceptions`() {
        responder = { 503 to "busy" }

        assertThrows(IOException::class.java) {
            kotlinx.coroutines.runBlocking { http.get("https://example.invalid/x") }
        }
    }

    @Test
    fun `kuwo pages are followed until the declared total`() = runTest {
        responder = { request ->
            val page = request.url.queryParameter("pn")!!.toInt()
            val songs = (0 until 2).joinToString(",") { """{"name":"歌${page * 2 + it}","artist":"歌手"}""" }
            200 to """{"title":"酷我歌单","total":5,"musiclist":[${if (page < 3) songs else ""}]}"""
        }
        val playlist = KuwoImportSource(http).playlist(1082685104L)!!

        assertEquals("酷我歌单", playlist.name)
        assertEquals(listOf("0", "1", "2"), requests.map { it.url.queryParameter("pn") })
        assertEquals(6, playlist.entries.size)
        assertEquals(0, playlist.missingCount)
    }

    @Test
    fun `a failing later page keeps what was already fetched`() = runTest {
        responder = { request ->
            if (request.url.queryParameter("pn") == "0") {
                200 to """{"title":"酷我歌单","total":4,"musiclist":[{"name":"歌0","artist":"a"},{"name":"歌1","artist":"a"}]}"""
            } else {
                500 to "oops"
            }
        }
        val playlist = KuwoImportSource(http).playlist(1L)!!

        assertEquals(2, playlist.entries.size)
        assertEquals(2, playlist.missingCount)
    }

    @Test
    fun `a failing first page is an error`() {
        responder = { 500 to "oops" }

        assertThrows(IOException::class.java) {
            kotlinx.coroutines.runBlocking { KuwoImportSource(http).playlist(1L) }
        }
    }

    @Test
    fun `kugou gcid is decoded then the collection and its name are fetched`() = runTest {
        responder = { request ->
            when (request.url.host) {
                "t.kugou.com" -> 200 to """{"data":{"list":[{"global_collection_id":"collection_3_606105881_4_0"}]}}"""
                "pubsongscdn.tx.kugou.com" ->
                    200 to """{"data":{"count":1,"info":[{"name":"周杰伦 - 晴天","timelen":269000}]}}"""
                else -> 200 to """{"data":{"specialname":"我喜欢"}}"""
            }
        }
        val playlist = KugouImportSource(http).collection("gcid_3zbivkavz4z072")!!

        assertEquals("我喜欢", playlist.name)
        assertEquals("晴天", playlist.entries.single().title)
        val decode = requests.first()
        assertEquals("POST", decode.method)
        assertEquals("""{"ret_info":1,"data":[{"id":"gcid_3zbivkavz4z072","id_type":2}]}""", decode.bodyText())
        // 请求体参与签名，改了请求体签名就得跟着变
        assertEquals(
            signKugouParams(
                "dfid=-&appid=1005&mid=0&clientver=20109&clienttime=640612895&uuid=-",
                KugouSignPlatform.ANDROID,
                decode.bodyText()
            ),
            decode.url.queryParameter("signature")
        )
        val songs = requests[1]
        assertEquals("collection_3_606105881_4_0", songs.url.queryParameter("global_collection_id"))
        assertEquals(32, songs.url.queryParameter("signature")?.length)
    }

    @Test
    fun `kugou playlist still imports when its name cannot be fetched`() = runTest {
        responder = { request ->
            if (request.url.encodedPath.endsWith("/special/song")) {
                200 to """{"data":{"total":1,"info":[{"filename":"周杰伦 - 晴天","duration":269}]}}"""
            } else {
                500 to "oops"
            }
        }
        val playlist = KugouImportSource(http).special(547134L)!!

        assertEquals("", playlist.name)
        assertEquals("周杰伦", playlist.entries.single().artist)
    }

    @Test
    fun `kugou code follows the collection it points to or reads the inline list`() = runTest {
        responder = { request ->
            when {
                request.url.encodedPath == "/command/" ->
                    200 to """{"status":1,"data":{"info":{"type":4,"name":"朋友的歌单"},"list":[{"filename":"周杰伦 - 晴天","duration":269}]}}"""
                else -> 200 to "{}"
            }
        }
        val playlist = KugouImportSource(http).code("40725013")!!

        assertEquals("朋友的歌单", playlist.name)
        assertEquals("晴天", playlist.entries.single().title)
        assertTrue(requests.single().bodyText().contains("\"data\":\"40725013\""))

        responder = { 200 to """{"status":0,"err_code":33011}""" }
        assertNull(KugouImportSource(http).code("1"))
    }

    @Test
    fun `fetch reports where a short link landed`() = runTest {
        responder = { 200 to "<html>gcid_abc</html>" }
        val page = http.fetch("https://t.kugou.com/abc")

        assertEquals("https://t.kugou.com/abc", page.finalUrl)
        assertEquals("<html>gcid_abc</html>", page.body)
    }
}
