package moe.ouom.neriplayer.kmp

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.engine.account.BiliAccount
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.mod.BiliRequests
import moe.ouom.neriplayer.kmp.net.encodeQuery

/** 模组增删用户哔哩哔哩收藏夹里的视频 */
class BiliFoldersForModsTest {
    /** 发出去的写入，以及平台不肯收的视频和它给的说法 */
    private val writes = mutableListOf<String>()
    private var refused: Pair<String, String>? = null
    private var saved: String? = null

    /** 编号接口和第几页内容给的回答 */
    private var named = """{"code":0,"data":[]}"""
    private val pages = HashMap<Int, String>()

    private val api = BiliApi(FakeHttp { request ->
        when {
            "/resource/ids" in request.url -> named
            "/resource/list" in request.url -> pages.getValue(request.url.substringAfter("pn=").substringBefore('&').toInt())
            else -> {
                val form = request.body!!.decodeToString()
                writes += form
                refused?.takeIf { (video, _) -> form.startsWith("rid=$video&") }?.second
                    ?: """{"code":${if (form.startsWith("rid=$saved&")) 11201 else 0}}"""
            }
        }
    })
    private val account = BiliAccount(BiliRequests(api) { 42L }, pauseMs = 0)

    private suspend fun signIn() = api.setCookies(mapOf("SESSDATA" to "session", "bili_jct" to "token"), "42")

    private fun video(id: Int) = SongItem(id.toLong(), "视频 $id", "UP", "Bilibili", 0L, 200_000, null, channelId = "bilibili", audioId = "$id")

    private fun naming(ids: IntRange) = """{"code":0,"data":[${ids.joinToString(",") { """{"id":$it,"type":2}""" }}]}"""

    private fun page(items: String, hasMore: Boolean) = """{"code":0,"data":{"info":{"id":1001,"media_count":1015},"has_more":$hasMore,"medias":$items}}"""

    private fun removing(vararg ids: Int) = encodeQuery(mapOf("resources" to ids.joinToString(",") { "$it:2" }))

    /** 编号接口最多给一千个，后面的要翻页才看得到 */
    @Test
    fun aVideoBehindTheFirstThousandCanBeRemoved() = runTest {
        signIn()
        named = naming(1..1000)
        pages[1] = page("""[{"id":7,"type":2,"bvid":"BV7","title":"还在"},{"id":2000,"type":12,"title":"音频"}]""", hasMore = true)
        pages[2] = page("""[{"id":1015,"type":2,"bvid":"BV1015","title":"已失效视频","attr":9}]""", hasMore = false)

        assertFailsWith<IOException>("音频不是要删的视频") { account.remove("1001", listOf(video(7), video(2000))) }
        assertEquals(2, account.remove("1001", listOf(video(7), video(1015))))
        assertTrue(writes.single().startsWith(removing(7, 1015) + "&"), writes.single())
    }

    @Test
    fun nothingIsRemovedWhileALargeFolderCannotBeRead() = runTest {
        signIn()
        named = naming(1..1000)
        pages[1] = page("""[{"id":7,"type":2}]""", hasMore = true)
        val unreadable = listOf(
            """{"code":-412,"message":"slow down"}""", """{"code":0}""", """{"code":0,"data":{}}""", page("""[{"title":"没有编号"}]""", hasMore = false),
            """{"code":0,"data":{"info":{"id":1001,"media_count":1015},"has_more":false}}""", page("null", hasMore = false)
        )
        for (answer in unreadable) {
            pages[2] = answer
            assertFailsWith<IOException>(answer) { account.remove("1001", listOf(video(7), video(1015))) }
        }
        assertTrue(writes.isEmpty())
        assertEquals(1, account.remove("1001", listOf(video(7))), "编号里就找得到的不用翻页")
    }

    @Test
    fun aVideoThatIsAlreadySavedDoesNotStopTheOthers() = runTest {
        signIn()
        named = naming(1..1000)
        refused = "1015" to """{"code":11201,"message":"已经收藏过了"}"""

        assertEquals(1, account.add("1001", listOf(video(7), video(1015), video(2000))), "只数新加进去的")
        assertEquals(listOf("rid=1015", "rid=2000"), writes.map { it.substringBefore('&') })
        assertEquals(0, account.add("1001", listOf(video(1015))), "全都早就收藏过")
    }

    @Test
    fun aRefusalAfterVideosThatWereAlreadySavedIsAFailure() = runTest {
        signIn()
        named = naming(1..1000)
        refused = "2000" to """{"code":-403,"message":"没有权限"}"""
        saved = "1015"
        assertFailsWith<IOException> { account.add("1001", listOf(video(1015), video(2000))) }
        assertEquals(2, writes.size)
    }

    @Test
    fun nothingIsWrittenWhileTheFolderDoesNotSayWhatIsInIt() = runTest {
        signIn()
        // 少报一个就看不出一千个已经给满，读得懂的再多也不能当真
        val almostAll = List(999) { """{"type":2,"id":${it + 100}}""" }
        val answers = listOf(
            """{"code":0}""", """{"code":0,"data":null}""", """{"code":0,"data":[{"bvid":"BV1"}]}""", """{"code":-403,"message":"没有权限"}""",
            """{"code":0,"data":[${(almostAll + "null").joinToString(",")}]}""",
            """{"code":0,"data":[${(almostAll + """{"type":2}""").joinToString(",")}]}"""
        )
        for (answer in answers) {
            named = answer
            assertFailsWith<IOException>(answer) { account.add("1001", listOf(video(11))) }
            assertFailsWith<IOException>(answer) { account.remove("1001", listOf(video(11))) }
        }
        assertTrue(writes.isEmpty())
        named = """{"code":0,"data":[]}"""
        assertEquals(1, account.add("1001", listOf(video(11))), "刚建好的空收藏夹照样能加")
    }
}
