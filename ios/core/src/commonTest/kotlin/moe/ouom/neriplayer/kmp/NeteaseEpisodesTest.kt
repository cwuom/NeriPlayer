package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.comments.BiliComments
import moe.ouom.neriplayer.kmp.comments.CommentSort
import moe.ouom.neriplayer.kmp.comments.NeteaseComments
import moe.ouom.neriplayer.kmp.comments.NeteaseGuard
import moe.ouom.neriplayer.kmp.comments.SongComments
import moe.ouom.neriplayer.kmp.model.ArtistRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.netease.NeteaseEpisodes
import moe.ouom.neriplayer.kmp.netease.NeteaseLogin
import moe.ouom.neriplayer.kmp.netease.NeteasePodcasts
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport

/** 播客单集的评论区：哪些歌要问，怎么从歌曲编号找到节目编号，找不到时不能退回歌曲的评论区 */
class NeteaseEpisodesTest {
    /** 问过什么，格式是 `接口 参数`；歌曲详情是加密的，只有接口 */
    private val calls = mutableListOf<String>()
    private var answer: (String) -> String = { error("not expected: $it") }
    private val http = FakeHttp { request ->
        val path = request.url.substringAfter("music.163.com").substringBefore('?')
        val call = if (path.startsWith("/weapi")) path.removePrefix("/weapi") else "${path.removePrefix("/api")} ${request.body?.decodeToString()}"
        calls += call
        answer(call)
    }
    private val transport = NeteaseTransport(http)
    private val episodes = NeteaseEpisodes(transport)
    private val episode = Song(Platform.NETEASE, "9001", "The first ferry", "Night Harbour", "Night Harbour")

    private suspend fun find(episodes: NeteaseEpisodes = this.episodes, id: String = "9001") = episodes.programId(episode.copy(id = id))
    private suspend fun failure(id: String = "9001") = assertFailsWith<NeriException> { find(id = id) }.kind

    /** 歌曲编号是节目编号加 8500 */
    private fun program(id: Int) = """{"id":$id,"name":"Episode $id","mainSong":{"id":${id + 8500}}}"""
    private fun programs(vararg ids: Int, more: Boolean = false) = """{"code":200,"more":$more,"programs":[${ids.joinToString { program(it) }}]}"""
    private fun found(vararg ids: Int) = """{"code":200,"data":{"resources":[${ids.joinToString { """{"baseInfo":${program(it)}}""" }}]}}"""
    private fun podcasts(vararg radios: Pair<Int, String>, count: Int = 0) =
        """{"code":200,"djRadios":[${radios.joinToString { (id, name) -> """{"id":$id,"name":"$name","programCount":$count}""" }}]}"""
    private fun detail(id: Int = 9001, host: Int = 77, album: String = "") = """{"code":200,"songs":[{"id":$id,"djId":$host,"al":{"id":0,"name":"$album"}}]}"""

    /** 翻过的节目单，格式是 `播客:从第几条起:是否从旧到新` */
    private fun pages() = calls.filter { it.startsWith("/dj/program") }.map { call ->
        val form = call.substringAfter(' ').split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
        "${form["radioId"]}:${form["offset"]}:${form["asc"]}"
    }

    @Test
    fun onlySongsWithoutCatalogNumbersAreAskedAbout() {
        assertTrue(episode.isEpisode && episode.mayBeEpisode)
        assertTrue(episode.copy(album = "[DJ节目]某某的DJ节目 第12期", albumId = "5", artists = listOf(ArtistRef("6", "某某"))).isEpisode)
        // 同步来的老数据丢了专辑，改过歌手的单集也对不上名字，样子看不出来，但是要问
        listOf(episode.copy(album = ""), episode.copy(artist = "改过的名字"), episode.copy(album = "", artist = "")).forEach {
            assertFalse(it.isEpisode)
            assertTrue(it.mayBeEpisode)
        }
        // 平台没给编号时写的是 0
        assertTrue(episode.copy(albumId = "0", artists = listOf(ArtistRef("0", "Night Harbour"))).mayBeEpisode)
        // 歌手的同名专辑有编号
        listOf(episode.copy(albumId = "5"), episode.copy(artists = listOf(ArtistRef("6", "Night Harbour"))), episode.copy(platform = Platform.SUBSONIC)).forEach {
            assertFalse(it.isEpisode || it.mayBeEpisode)
        }
        assertFalse(episode.fitsNeteasePlaylist)
        assertTrue(episode.copy(albumId = "5").fitsNeteasePlaylist)
        assertFalse(episode.copy(albumId = "5", platform = Platform.BILIBILI).fitsNeteasePlaylist)
    }

    @Test
    fun ordinarySongsKeepTheirThreadWithoutAsking() = runTest {
        assertEquals("R_SO_4_186016", NeteaseComments(transport, episodes).thread(song("186016").copy(albumId = "18903")))
        assertEquals(emptyList(), calls)
        answer = { detail(host = 0) }
        assertEquals("R_SO_4_9001", NeteaseComments(transport, episodes).thread(episode))
    }

    @Test
    fun episodesThatWereListedNeedNoRequest() = runTest {
        answer = { programs(501, 502) }
        val shown = NeteasePodcasts(transport, episodes).programs("11", 0).songs
        calls.clear()
        assertEquals(listOf("A_DJ_1_501", "A_DJ_1_502"), shown.map { NeteaseComments(transport, episodes).thread(it) })
        assertEquals(emptyList(), calls)
    }

    @Test
    fun readingUsesTheThreadOfTheEpisode() = runTest {
        answer = { call ->
            when {
                call == "/v3/song/detail" -> detail()
                call.startsWith("/search/voice/get") -> found(501)
                else -> """{"code":200,"data":{"totalCount":36,"comments":[{"commentId":1,"content":"好听"}]}}"""
            }
        }
        val comments = SongComments(NeteaseComments(transport, episodes), BiliComments(BiliApi(http)))
        assertEquals(36, comments.page(episode, CommentSort.HOT, 1, null).total)
        assertTrue("threadId=A_DJ_1_501&" in calls.last(), calls.last())
        comments.page(episode.copy(albumId = "5"), CommentSort.HOT, 1, null)
        assertTrue("threadId=R_SO_4_9001&" in calls.last(), calls.last())
    }

    /** 读、回复、点赞和发表都一样：说不准时报错，什么都不发 */
    @Test
    fun nothingFallsBackToTheThreadOfTheSong() = runTest {
        transport.setCookies(mapOf("MUSIC_U" to "u", "__csrf" to "c"))
        answer = { if (it == "/v3/song/detail") """{"code":200,"songs":[]}""" else found() }
        var tokens = 0
        val login = NeteaseLogin(42, checkNotNull(transport.pin()))
        val comments = SongComments(NeteaseComments(transport, episodes) { login }, BiliComments(BiliApi(http)))
        comments.useGuard(object : NeteaseGuard {
            override fun token(userAgent: String?, done: (String?) -> Unit) { tokens++; done("checked") }
        })
        listOf<suspend () -> Any?>(
            { comments.page(episode, CommentSort.HOT, 1, null) }, { comments.replies(episode, "7", 1, null) }, { comments.setLiked(episode, "7", true, "42") },
            { comments.send(episode, "好听", null, null, "42") }, { comments.send(episode, "是的", "7", null, "42") }
        ).forEach { ask -> assertEquals(ErrorKind.NOT_FOUND, assertFailsWith<NeriException> { ask() }.kind) }
        assertEquals(setOf("/v3/song/detail", "/search/voice/get"), calls.map { it.substringBefore(' ') }.toSet())
        assertEquals(0, tokens)
    }

    /** 找单集和取校验码都要一会儿，这段时间里换了账号，话不能用另一个人的名字发出去 */
    @Test
    fun nothingIsSentWhenTheAccountChangesMeanwhile() = runTest {
        transport.setCookies(mapOf("MUSIC_U" to "a", "__csrf" to "x"))
        answer = { call ->
            when {
                call == "/v3/song/detail" -> detail()
                call.startsWith("/search") -> found(501)
                else -> """{"code":200}"""
            }
        }
        val login = NeteaseLogin(42, checkNotNull(transport.pin()))
        val comments = NeteaseComments(transport, episodes) { login }
        val token = CompletableDeferred<(String?) -> Unit>()
        comments.guard = object : NeteaseGuard {
            override fun token(userAgent: String?, done: (String?) -> Unit) { token.complete(done) }
        }
        val sending = async { runCatching { comments.send(episode, "好听", null, "42") } }
        val done = token.await()
        transport.setCookies(mapOf("MUSIC_U" to "b", "__csrf" to "y"))
        done("checked")
        assertEquals(ErrorKind.LOGIN_REQUIRED, (sending.await().exceptionOrNull() as NeriException).kind)
        assertFalse(calls.any { "comments" in it })
    }

    @Test
    fun aSongWithoutAHostIsAskedAboutOnce() = runTest {
        answer = { detail(host = 0) }
        assertNull(find())
        assertNull(find())
        assertEquals(listOf("/v3/song/detail"), calls)
    }

    @Test
    fun aSongTheServerSaysNothingAboutIsNotTakenForAnOrdinaryOne() = runTest {
        answer = { if (it == "/v3/song/detail") """{"code":200,"songs":[]}""" else found(501) }
        assertEquals(501L, find())
        assertEquals(ErrorKind.NOT_FOUND, failure("9100"))
        listOf("""{"id":9100}""", """{"id":9100,"djId":null}""").forEach { row ->
            answer = { if (it == "/v3/song/detail") """{"code":200,"songs":[$row]}""" else found() }
            assertEquals(ErrorKind.NOT_FOUND, failure("9100"), row)
        }
        assertFalse(calls.any { it.startsWith("/djradio") })
    }

    /** 平台嫌请求太多时照实说，不能说成找不到 */
    @Test
    fun aRefusalIsReportedAsTooManyRequests() = runTest {
        listOf(405, 406, 408, 415, 416).forEach { code ->
            val refused = """{"code":$code}"""
            answer = { refused }
            assertEquals(ErrorKind.RATE_LIMITED, failure(), "$code")
            answer = { call ->
                when {
                    call == "/v3/song/detail" -> detail()
                    call.startsWith("/search") -> found()
                    call.startsWith("/djradio") -> podcasts(11 to "Night Harbour")
                    else -> refused
                }
            }
            assertEquals(ErrorKind.RATE_LIMITED, failure(), "$code")
        }
    }

    @Test
    fun theTitleFindsItAndTheAnswerIsRemembered() = runTest {
        answer = { if (it == "/v3/song/detail") detail() else found(500, 501) }
        assertEquals(501L, find())
        assertEquals("/search/voice/get keyword=The%20first%20ferry&scene=normal&limit=30&offset=0", calls.last())
        assertEquals(501L, find())
        assertEquals(500L, find(id = "9000"), "一起搜到的也记住了")
        assertEquals(2, calls.size)
    }

    @Test
    fun theTitleGivenByTheUserIsNotSearchedFor() = runTest {
        answer = { if ("detail" in it) detail() else found(501) }
        val renamed = episode.copy(title = "My own title")
        assertEquals(501L, NeteaseEpisodes(transport) { it.copy(title = episode.title) }.programId(renamed))
        assertEquals("/search/voice/get keyword=The%20first%20ferry&scene=normal&limit=30&offset=0", calls.last())
    }

    @Test
    fun aCommonTitleIsLookedUpInThePodcastItself() = runTest {
        answer = { call ->
            when {
                call == "/v3/song/detail" -> detail()
                call.startsWith("/search") -> found(1)
                call == "/djradio/get/byuser userId=77" -> podcasts(10 to "Another show", 11 to " Night Harbour ")
                pages().last() == "11:0:false" -> programs(700, more = true)
                pages().last() == "11:1:false" -> programs(501, more = true)
                else -> error("not expected: $call")
            }
        }
        assertEquals(501L, find())
    }

    @Test
    fun aRenamedPodcastIsFoundAmongTheOthersOfTheHost() = runTest {
        answer = { call ->
            when {
                call == "/v3/song/detail" -> detail()
                call.startsWith("/djradio") -> podcasts(10 to "Another show", 11 to "New name")
                "radioId=10" in call -> programs(700)
                "radioId=11" in call -> programs(501)
                else -> throw NeriException(ErrorKind.TIMEOUT, "search is down")
            }
        }
        assertEquals(501L, find(), "搜索不是唯一的办法")
        assertEquals(501L, NeteaseEpisodes(transport).programId(episode.copy(title = " ", album = "")), "没有标题可以搜")
        assertEquals(1, calls.count { it.startsWith("/search") })
    }

    @Test
    fun oneLookupDoesNotUseUpWhatTheServerAllows() = runTest {
        answer = { call ->
            when {
                call == "/v3/song/detail" -> detail()
                call.startsWith("/search") -> found()
                call.startsWith("/djradio") -> podcasts(10 to "One", 11 to "Two", 12 to "Three")
                "radioId=10" in call -> programs(700)
                else -> programs(701, more = true)
            }
        }
        assertEquals(ErrorKind.NOT_FOUND, failure())
        assertEquals(listOf("10:0:false", "11:0:false", "11:1:false", "11:2:false"), pages())
    }

    /** 三千期的播客从头翻要翻很久，歌曲详情里写着大约是第几期 */
    @Test
    fun anOldEpisodeOfALongPodcastIsLookedUpAroundItsNumber() = runTest {
        var number = 1200
        var count = 3000
        answer = { call ->
            when {
                call == "/v3/song/detail" -> detail(album = "[DJ节目]Someone的DJ节目 第${number}期")
                call.startsWith("/search") -> found()
                call.startsWith("/djradio") -> podcasts(11 to "Night Harbour", count = count)
                pages().last() in setOf("11:1050:true", "11:1:false") -> programs(501, more = true)
                else -> programs(700, more = true)
            }
        }
        suspend fun asked(): List<String> {
            calls.clear()
            assertEquals(501L, find(NeteaseEpisodes(transport)))
            return pages()
        }
        assertEquals(listOf("11:1050:true"), asked())
        number = 3
        assertEquals(listOf("11:0:true", "11:0:false", "11:1:false"), asked(), "期数帮不上忙时从最新的翻")
        count = 200
        assertEquals(listOf("11:0:false", "11:1:false"), asked(), "短的一页就装得下")
    }

    @Test
    fun theNextLookupGoesOnWhereTheLastOneStopped() = runTest {
        var id = 9001
        answer = { call ->
            when {
                call == "/v3/song/detail" -> detail(id)
                call.startsWith("/search") -> found()
                call.startsWith("/djradio") -> podcasts(11 to "Night Harbour")
                pages().last() == "11:4:false" -> programs(501, more = true)
                pages().last() == "11:5:false" -> programs(502)
                else -> programs(700, more = true)
            }
        }
        assertEquals(ErrorKind.NOT_FOUND, failure())
        assertEquals(501L, find())
        id = 9002
        assertEquals(502L, find(id = "9002"))
        assertEquals((0..5).map { "11:$it:false" }, pages())
        id = 9999
        failure("9999")
        assertEquals((0..3).map { "11:$it:false" }, pages().drop(6), "到头以后从最新的重新翻")
    }

    @Test
    fun twoQuestionsAtTheSameTimeAreAnsweredByOneLookup() = runTest {
        answer = { if (it == "/v3/song/detail") detail() else found(501) }
        val answers = withContext(Dispatchers.Default) { List(2) { async { find() } }.awaitAll() }
        assertEquals(listOf<Long?>(501L, 501L), answers)
        assertEquals(2, calls.size)
    }

    @Test
    fun aRefusalIsPassedOnWithItsReason() = runTest {
        answer = { if (it == "/v3/song/detail") detail() else """{"code":406}""" }
        assertEquals(ErrorKind.RATE_LIMITED, failure())
        answer = { if (it == "/v3/song/detail") """{"code":200,"songs":[]}""" else """{"code":406}""" }
        assertEquals(ErrorKind.RATE_LIMITED, failure(), "只剩搜索一个办法")
        // 404 是没找到这一期，不能显示成评论区关了
        answer = { """{"code":404}""" }
        assertEquals(ErrorKind.NOT_FOUND, failure())
    }
}
