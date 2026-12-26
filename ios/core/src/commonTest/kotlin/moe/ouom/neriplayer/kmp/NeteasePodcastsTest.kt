package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.EpisodeFacts
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpRequest
import moe.ouom.neriplayer.kmp.net.HttpResponse
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.netease.NeteasePodcasts
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport

class NeteasePodcastsTest {
    private val asked = mutableListOf<String>()
    private val answers = ArrayDeque<String>()
    private var onAsked: suspend () -> Unit = {}
    private val transport = NeteaseTransport(object : HttpTransport {
        override suspend fun execute(request: HttpRequest): HttpResponse {
            asked += request.url.substringAfter("music.163.com").substringBefore('?') + " " + request.body?.decodeToString().orEmpty()
            onAsked()
            return HttpResponse(200, emptyMap(), emptyMap(), answers.removeFirst().encodeToByteArray(), request.url)
        }
    })
    private val podcasts = NeteasePodcasts(transport)
    private val ref = CollectionRef(Platform.NETEASE, CollectionKind.PODCAST, "7", "夜航电台")

    @Test
    fun showsComeWithTheirHostAndSize() = runTest {
        answers += """{"code":200,"djRadios":[
            {"id":7,"name":" 夜航电台 ","picUrl":"http://p1.music.126.net/a.jpg","programCount":77,"playCount":2082,"dj":{"nickname":"主播"},"category":"情感"},
            {"id":8,"name":"没有主播","category":"情感"},{"id":0,"name":"坏的"},{"id":9,"name":""}]}"""
        val (first, second) = podcasts.hot().also { assertEquals(2, it.size) }
        assertEquals(CollectionRef(Platform.NETEASE, CollectionKind.PODCAST, "7", "夜航电台", "主播", "https://p1.music.126.net/a.jpg", 77, 2082), first)
        assertEquals("情感", second.subtitle)
        assertEquals("/api/djradio/hot/v1 limit=30&offset=0", asked.single())
    }

    @Test
    fun detailListsTheNewestEpisodesFirst() = runTest {
        answers += """{"code":200,"djRadio":{"id":7,"name":"夜航电台","desc":"介绍\n","subCount":13032,"programCount":4,"subed":true}}"""
        answers += """{"code":200,"count":4,"programs":[
            {"id":31,"name":"第四期","coverUrl":"http://p1.music.126.net/b.jpg","duration":60000,"createTime":1795019807286,"listenerCount":31931,"mainSong":{"id":101,"duration":1},"radio":{"name":"夜航电台"}},
            {"id":30,"name":"没有音频"},
            {"id":29,"mainTrackId":102,"name":"第二期","dj":{"nickname":"主播"},"mainSong":null}]}"""
        val detail = podcasts.detail(ref)
        assertEquals(listOf("101" to "第四期", "102" to "第二期"), detail.songs.map { it.id to it.title })
        assertEquals(listOf("夜航电台", "主播"), detail.songs.map { it.artist })
        assertEquals(60_000L, detail.songs.first().durationMs)
        assertEquals(EpisodeFacts(1795019807286, 31931), detail.episodes[detail.songs.first().key])
        assertEquals("介绍", detail.description)
        assertEquals(13032L, detail.followers)
        assertTrue(detail.isSubscribed)
        assertEquals("3", detail.next, "跳过的一期也占一条，不然下一页会重复")

        answers += """{"code":200,"count":4,"programs":[{"id":28,"name":"第一期","mainSong":{"id":103}}]}"""
        val last = podcasts.programs("7", 3)
        assertEquals(listOf("103"), last.songs.map { it.id })
        assertNull(last.cursor)
        assertTrue(asked.last().contains("offset=3"))
    }

    @Test
    fun subscriptionsReadEveryPage() = runTest {
        answers += """{"code":200,"hasMore":true,"djRadios":[{"id":7,"name":"甲"},{"id":8,"name":"乙"}]}"""
        answers += """{"code":200,"hasMore":false,"djRadios":[{"id":8,"name":"乙"},{"id":9,"name":"丙"}]}"""
        assertEquals(listOf("甲", "乙", "丙"), podcasts.subscriptions().map { it.title })
        assertEquals(2, asked.size)
    }

    @Test
    fun subscriptionsAreNeverMixedFromTwoAccounts() = runTest {
        transport.setCookies(mapOf("MUSIC_U" to "a", "__csrf" to "x"))
        val before = transport.pin()
        answers += """{"code":200,"hasMore":true,"djRadios":[{"id":7,"name":"甲"}]}"""
        onAsked = { transport.setCookies(mapOf("MUSIC_U" to "b", "__csrf" to "y")) }
        val error = assertFailsWith<NeriException> { podcasts.subscriptions(before) }
        assertEquals(ErrorKind.LOGIN_REQUIRED, error.kind)
        assertEquals(1, asked.size)
    }

    @Test
    fun refusalsAreNotEmptyLists() = runTest {
        answers += """{"code":400,"msg":"参数错误","data":null}"""
        assertFailsWith<NeriException> { podcasts.hot() }
    }

    /** 业务码是 200 却没有该有的内容，和安卓一样算出错，不能悄悄当成最后一页 */
    @Test
    fun answersWithoutTheirListsAreFailures() = runTest {
        val radio = """{"code":200,"djRadio":{"id":7,"name":"夜航电台"}}"""
        listOf<Pair<List<String>, suspend () -> Any>>(
            listOf("""{"code":200}""") to { podcasts.hot() },
            listOf("""{"code":200,"djRadios":null}""") to { podcasts.recommended() },
            listOf("""{"code":200,"count":300}""") to { podcasts.programs("7", 100) },
            listOf("""{"code":200,"hasMore":true}""") to { podcasts.subscriptions() },
            listOf("""{"code":200}""") to { podcasts.detail(ref) },
            listOf(radio, """{"code":200,"programs":{}}""") to { podcasts.detail(ref) }
        ).forEach { (replies, ask) ->
            answers.clear()
            answers += replies
            assertEquals(ErrorKind.BAD_RESPONSE, assertFailsWith<NeriException> { ask() }.kind, replies.last())
        }
        answers += """{"code":200,"programs":[]}"""
        assertEquals(emptyList(), podcasts.programs("7", 0).songs)
    }

    @Test
    fun subscribingStopsWhenTheAccountChanged() = runTest {
        transport.setCookies(mapOf("MUSIC_U" to "a", "__csrf" to "x"))
        val before = transport.pin()
        transport.setCookies(mapOf("MUSIC_U" to "b", "__csrf" to "y"))
        val error = assertFailsWith<NeriException> { podcasts.setSubscribed("7", isOn = true, before) }
        assertEquals(ErrorKind.LOGIN_REQUIRED, error.kind)
        assertEquals(emptyList(), asked)
    }

    @Test
    fun aSubscriptionCountsOnlyWhenNeteaseSaysSo() = runTest {
        val podcasts = NeteasePodcasts(NeteaseTransport(FakeHttp { "{}" }))
        assertEquals(ErrorKind.BAD_RESPONSE, assertFailsWith<NeriException> { podcasts.setSubscribed("7", isOn = true, null) }.kind)
    }
}
