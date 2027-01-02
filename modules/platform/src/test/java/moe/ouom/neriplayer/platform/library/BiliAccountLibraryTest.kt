package moe.ouom.neriplayer.platform.library

import java.io.IOException
import java.net.URLDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.bilibili.api.auth.BiliCookieSource
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.playlistimport.match.ImportTrackCandidate
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BiliAccountLibraryTest {
    private val writes = mutableListOf<Pair<String, Map<String, String>>>()
    private var refusedVideo: String? = null
    private var refusal = """{"code":-403,"message":"no access"}"""
    private val repeatable = mutableListOf<Boolean>()
    private val answers = hashMapOf("resource/ids" to """{"code":0,"data":[]}""")
    private var cookies = mapOf("SESSDATA" to "session", "bili_jct" to "token", "DedeUserID" to "42")

    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val path = request.url.encodedPath.removePrefix("/x/v3/fav/")
        if (request.method == "POST") {
            writes += path to form(request)
            repeatable += chain.retryOnConnectionFailure || chain.followRedirects
        }
        val body = refusal.takeIf { request.method == "POST" && form(request)["rid"].let { it != null && it == refusedVideo } }
            ?: answers["$path?pn=${request.url.queryParameter("pn")}"] ?: answers[path]
            ?: """{"code":0,"data":{"wbi_img":{"img_url":"$WBI","sub_url":"$WBI"}}}"""
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()
    private val library = BiliAccountLibrary(BiliClient(BiliCookieSource { cookies }, http), pauseMs = 0L)

    private fun form(request: Request): Map<String, String> =
        Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8().split("&").associate {
            val (name, value) = it.split("=", limit = 2)
            name to URLDecoder.decode(value, "UTF-8")
        }

    private fun video(id: String) = SongItem(1L, "video", "author", "Bilibili", 0L, 200_000, null, channelId = "bilibili", audioId = id)

    @Test
    fun `folders are the playlists of the account`(): Unit = runBlocking {
        answers["folder/created/list-all"] =
            """{"code":0,"data":{"count":1,"list":[{"id":1001,"title":"收藏","media_count":3,"cover":"https://i0.hdslb.com/a.jpg"}]}}"""

        assertEquals(listOf(AccountPlaylist("1001", "收藏", 3, coverUrl = "https://i0.hdslb.com/a.jpg")), library.playlists())
    }

    private fun folderPage(total: Int, ids: IntRange) = """{"code":0,"data":{"info":{"id":1001,"title":"收藏","media_count":$total},"has_more":${ids.last < total},
        "medias":[${ids.joinToString(",") { """{"id":$it,"type":2,"bvid":"BV$it","title":"video $it","duration":200,"upper":{"name":"author"}}""" }}]}}"""

    @Test
    fun `a missing created folder page cannot become a complete account playlist list`() = runTest {
        answers["folder/created/list-all"] = """{"code":0,"data":{"count":2,"list":[{"id":1,"title":"First"}]}}"""
        answers["folder/created/list?pn=1"] = """{"code":-403}"""
        val error = runCatching { library.playlists() }.exceptionOrNull()
        assertTrue(error is IOException && "could not be read completely" in error.message.orEmpty())

        answers["folder/created/list?pn=1"] = """{"code":0,"data":{"list":[{"id":2,"title":"Second"}]}}"""
        assertEquals(listOf("1", "2"), library.playlists().map { it.id })
    }

    @Test
    fun `what Bilibili says about a refused folder list stays inside the app`(): Unit = runBlocking {
        answers["folder/created/list-all"] = """{"code":-101,"message":"13800000000 is signed out"}"""
        val error = assertThrows(IOException::class.java) { runBlocking { library.playlists() } }
        assertEquals("Bili created folders failed: code=-101", error.message)
    }

    @Test
    fun `a folder is read to its end or not at all`(): Unit = runBlocking {
        answers["resource/list?pn=1"] = folderPage(25, 1..20)
        answers["resource/list?pn=2"] = folderPage(25, 21..25)
        assertEquals(25, library.songs("1001").size)
        assertEquals("the title comes from the account", listOf("video 3"), library.find("1001", listOf(video("3"), video("99"))).map { it.name })
        answers["resource/list?pn=2"] = """{"code":-412,"message":"slow down"}"""
        assertRefused("could not be read completely") { library.songs("1001") }
        assertRefused("is not a playlist") { library.songs("+1001") }
    }

    @Test
    fun `a new folder is private`(): Unit = runBlocking {
        answers["folder/add"] = """{"code":0,"data":{"id":2002}}"""

        assertEquals("2002", library.create("trip & more"))
        assertEquals("folder/add" to mapOf("title" to "trip & more", "privacy" to "1", "csrf" to "token"), writes.single())
    }

    @Test
    fun `videos that are already in the folder are not sent again`(): Unit = runBlocking {
        answers["resource/ids"] = """{"code":0,"data":[{"id":11,"type":2},{"id":12,"type":12}]}"""

        assertEquals(2, library.add("1001", listOf(video("11"), video("12"), video("13"), video("13"))))
        assertEquals(listOf("12", "13"), writes.map { it.second["rid"] })
        assertEquals(mapOf("rid" to "12", "type" to "2", "add_media_ids" to "1001", "csrf" to "token"), writes.first().second)
    }

    @Test
    fun `a video can be named by its BV number`(): Unit = runBlocking {
        library.add("1001", listOf(video("BV17x411w7KC")))
        assertEquals("170001", writes.single().second["rid"])
        assertRefused("is not a video") { library.add("1001", listOf(video("nonsense"))) }
        // 旧版收藏的分 P，数字是视频号乘一万再加序号
        library.add("1001", listOf(video("1700010003").copy(album = "Bilibili|3|BV17x411w7KC")))
        assertEquals(listOf("170001", "170001"), writes.map { it.second["rid"] })
    }

    @Test
    fun `only videos in the folder are removed`(): Unit = runBlocking {
        answers["resource/ids"] = """{"code":0,"data":[{"id":11,"type":2},{"id":12,"type":2}]}"""

        assertEquals(2, library.remove("1001", listOf(video("11"), video("12"), video("99"))))
        assertEquals(
            "resource/batch-del" to mapOf("resources" to "11:2,12:2", "media_id" to "1001", "platform" to "web", "csrf" to "token"),
            writes.single()
        )
    }

    private fun folderNaming(ids: IntRange) =
        """{"code":0,"data":[${ids.joinToString(",") { """{"id":$it,"type":2}""" }}]}"""

    @Test
    fun `a video behind the first thousand of a large folder can be removed`(): Unit = runBlocking {
        // 编号接口最多给 1000 个，第 1015 个要翻页才看得到；只排两页，不用等几十页之间的间隔
        answers["resource/ids"] = folderNaming(1..1000)
        answers["resource/list?pn=1"] = folderPage(25, 1..20)
        answers["resource/list?pn=2"] = folderPage(25, 1011..1015)

        assertEquals(2, library.remove("1001", listOf(video("7"), video("1015"))))
        assertEquals("7:2,1015:2", writes.single().second["resources"])

        assertRefused("were not found in the folder") { library.remove("1001", listOf(video("7"), video("2000"))) }
        val unreadable = listOf(
            """{"code":-412,"message":"slow down"}""", """{"code":0,"data":{}}""",
            """{"code":0,"data":{"info":{"id":1001,"media_count":25},"has_more":false}}""",
            folderPage(25, 1011..1015).replace("\"id\":1001", "\"id\":1002")
        )
        for (answer in unreadable) {
            answers["resource/list?pn=2"] = answer
            assertRefused("could not be read completely") { library.remove("1001", listOf(video("7"), video("1015"))) }
        }
        assertEquals("nothing is removed while the folder cannot be read", 1, writes.size)
    }

    @Test
    fun `a video behind the first thousand of a large folder does not stop the others from going in`(): Unit = runBlocking {
        answers["resource/ids"] = folderNaming(1..1000)
        refusedVideo = "1015"
        refusal = """{"code":11201,"message":"already saved"}"""

        assertEquals("only new ones count", 1, library.add("1001", listOf(video("1015"), video("2000"))))
        assertEquals(listOf("1015", "2000"), writes.map { it.second["rid"] })
        assertEquals("all of them were there", 0, library.add("1001", listOf(video("1015"))))
        answers["resource/deal"] = """{"code":-403,"message":"no access"}"""
        assertRefused("refused with code -403") { library.add("1001", listOf(video("1015"), video("2000"))) }
    }

    @Test
    fun `nothing is written while the folder does not say what is in it`(): Unit = runBlocking {
        for (answer in listOf("""{"code":0,"data":null}""", """{"code":-403,"message":"no access"}""")) {
            answers["resource/ids"] = answer
            assertThrows(answer, IOException::class.java) { runBlocking { library.add("1001", listOf(video("11"))) } }
            assertThrows(answer, IOException::class.java) { runBlocking { library.remove("1001", listOf(video("11"))) } }
        }
        assertTrue(writes.isEmpty())
    }

    @Test
    fun `videos that went in before a refusal are counted`(): Unit = runBlocking {
        refusedVideo = "13"
        assertEquals(2, library.add("1001", listOf(video("11"), video("12"), video("13"), video("14"))))
        assertEquals("nothing goes out after the refusal", listOf("11", "12", "13"), writes.map { it.second["rid"] })
        assertEquals("the network layer repeats nothing", listOf(false, false, false), repeatable)
        refusal = "<html>slow down</html>"
        assertEquals("an answer nobody can read is a refusal", 2, library.add("1001", listOf(video("11"), video("12"), video("13"))))
        assertRefused("unexpected answer") { library.add("1001", listOf(video("13"))) }
    }

    @Test
    fun `a long change ends when it is cancelled`(): Unit = runBlocking {
        val slow = BiliAccountLibrary(BiliClient(BiliCookieSource { cookies }, http), pauseMs = 60_000L)
        val change = launch(Dispatchers.Default) { slow.add("1001", listOf(video("11"), video("12"))) }
        while (writes.isEmpty()) delay(5)
        withTimeout(5_000) { change.cancelAndJoin() }
        assertEquals(1, writes.size)
    }

    @Test
    fun `a refusal is passed on without what Bilibili wrote`(): Unit = runBlocking {
        answers["resource/deal"] = """{"code":-403,"message":"13800000000 has no access"}"""
        val refused = assertThrows(IOException::class.java) { runBlocking { library.add("1001", listOf(video("11"))) } }
        assertEquals("Bilibili refused with code -403", refused.message)
        assertEquals("the write is sent once", 1, writes.size)
        assertRefused("no list of liked songs") { library.setLiked(video("11"), true) }
    }

    @Test
    fun `the video that fits best is the match`(): Unit = runBlocking {
        answers["/x/web-interface/wbi/search/type"] = """{"code":0,"data":{"result":[
            {"type":"video","aid":5,"bvid":"BV17x411w7KC","title":"周杰伦 晴天 官方MV","author":"a","duration":"4:29","play":10},
            {"type":"video","aid":6,"bvid":"BV1xx411c7mD","title":"晴天 钢琴教学","author":"b","duration":"14:29","play":10}]}}"""

        val match = library.match(ImportTrackCandidate("晴天", "周杰伦", durationMs = 269_000))
        assertEquals(5L, match?.song?.id)
        assertTrue(checkNotNull(match).sure)
    }

    @Test
    fun `nothing works without an account`(): Unit = runBlocking {
        cookies = emptyMap()
        assertFalse(library.signedIn)
        assertRefused("not signed in") { library.playlists() }
        assertRefused("not signed in") { library.create("trip") }
        assertTrue(writes.isEmpty())
    }

    private fun assertRefused(reason: String, action: suspend () -> Unit) {
        val error = assertThrows(IOException::class.java) { runBlocking { action() } }
        assertTrue("${error.message}", reason in error.message.orEmpty())
    }

    private companion object {
        const val WBI = "https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png"
    }
}
