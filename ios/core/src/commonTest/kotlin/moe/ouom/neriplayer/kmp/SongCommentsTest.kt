package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.comments.BiliComments
import moe.ouom.neriplayer.kmp.comments.CommentSort
import moe.ouom.neriplayer.kmp.comments.NeteaseComments
import moe.ouom.neriplayer.kmp.comments.NeteaseGuard
import moe.ouom.neriplayer.kmp.comments.SongComments
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.netease.NeteaseLogin
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport

class SongCommentsTest {
    /** 曲库里的歌带着专辑编号，不用先问是不是播客 */
    private fun song(id: String, platform: Platform = Platform.NETEASE) = song(id, 200_000, platform).copy(albumId = "1")

    private fun comments(http: FakeHttp, bili: BiliApi = BiliApi(http)) = SongComments(NeteaseComments(NeteaseTransport(http)), BiliComments(bili))

    @Test
    fun neteaseCommentsCarryQuotesEmotesAndReplies() = runTest {
        val http = FakeHttp {
            """{"code":200,"data":{"totalCount":41,"hasMore":true,"cursor":"1700","comments":[
                {"commentId":1,"user":{"nickname":"甲","avatarUrl":"http://p1.music.126.net/a.jpg"},"content":"好听[爱心][没有这个]","likedCount":9,"liked":true,"time":1700000000000,
                 "beReplied":[{"user":{"nickname":"乙"},"content":null,"status":-5}],
                 "showFloorComment":{"replyCount":3,"comments":[{"commentId":2,"user":{"nickname":"丙"},"content":"同感"}]}}]}}"""
        }
        val source = comments(http)
        val page = source.page(song("186016"), CommentSort.NEWEST, 1, null)
        val first = page.comments.single()
        assertEquals("https://p1.music.126.net/a.jpg", first.avatarUrl)
        assertEquals(listOf("[爱心]"), first.emotes.map { it.token })
        assertEquals("乙", first.quotedName)
        assertNull(first.quotedText)
        assertEquals(3L, first.replyCount)
        assertEquals("同感", first.previews.single().text)
        assertTrue(page.hasMore)
        // 游标没往前走就是到底了
        assertFalse(source.page(song("186016"), CommentSort.NEWEST, 2, "1700").hasMore)
        assertEquals(3, source.sorts(song("1")).size)
    }

    @Test
    fun bilibiliCommentsKeepPicturesAndStopAtTheEnd() = runTest {
        val http = FakeHttp { request ->
            if ("/x/v2/reply" !in request.url) return@FakeHttp """{"code":0,"data":{"b_3":"x","b_4":"y"}}"""
            """{"code":0,"data":{"page":{"num":1,"count":2},"replies":[
                {"rpid":11,"member":{"uname":"甲","avatar":"//i0.hdslb.com/a.jpg","level_info":{"current_level":5}},"like":3,"action":1,"rcount":2,"ctime":1700000000,
                 "content":{"message":"[doge] 好","emote":{"[doge]":{"url":"http://i0.hdslb.com/doge.png"}},"pictures":[{"img_src":"http://i0.hdslb.com/p.jpg","img_width":800,"img_height":600}]},
                 "replies":[{"rpid":12,"member":{"uname":"乙"},"content":{"message":"回复"}}]},
                {"rpid":13,"member":{"uname":"丙"},"content":{"message":"沙发"}}]}}"""
        }
        val source = comments(http)
        val page = source.page(song("BV17x411w7KC", platform = Platform.BILIBILI), CommentSort.HOT, 1, null)
        assertTrue("oid=170001" in http.requests.last().url)
        assertFalse(page.hasMore)
        assertEquals(1_700_000_000_000L, page.comments[0].timeMs)
        assertEquals("https://i0.hdslb.com/doge.png", page.comments[0].emotes.single().url)
        assertEquals(800, page.comments[0].pictures.single().width)
        assertEquals("回复", page.comments[0].previews.single().text)
    }

    /** 在回复页里登录以后，主评论点没点过赞只能从这里知道 */
    @Test
    fun repliesBringTheCommentTheyBelongTo() = runTest {
        val http = FakeHttp { request ->
            when {
                "/x/v2/reply/reply" in request.url ->
                    """{"code":0,"data":{"page":{"num":1,"count":1},"root":{"rpid":11,"action":1,"like":4,"content":{"message":"楼主"}},"replies":[{"rpid":12,"content":{"message":"回复"}}]}}"""
                "/comment/floor/get" in request.url ->
                    """{"code":200,"data":{"ownerComment":{"commentId":7,"content":"楼主","liked":true,"likedCount":9},"comments":[{"commentId":8,"content":"回复"}],"hasMore":false,"totalCount":1}}"""
                else -> """{"code":0,"data":{"b_3":"x","b_4":"y"}}"""
            }
        }
        val source = comments(http)
        val video = source.replies(song("BV17x411w7KC", platform = Platform.BILIBILI), "11", 1, null)
        assertEquals(listOf("12"), video.comments.map { it.id })
        assertEquals(true to 4L, video.root?.let { it.isLiked to it.likes })
        val track = source.replies(song("186016"), "7", 1, null)
        assertEquals(listOf("8"), track.comments.map { it.id })
        assertEquals(true to 9L, track.root?.let { it.isLiked to it.likes })
    }

    @Test
    fun likingNeedsAnAccountAndSendsItsToken() = runTest {
        val http = FakeHttp { """{"code":0}""" }
        val bili = BiliApi(http)
        val source = comments(http, bili)
        val video = song("BV17x411w7KC", platform = Platform.BILIBILI)
        val refused = assertFailsWith<NeriException> { source.setLiked(video, "11", true, "42") }
        assertEquals(ErrorKind.LOGIN_REQUIRED, refused.kind)
        assertTrue(http.requests.isEmpty())
        bili.setCookies(mapOf("SESSDATA" to "s", "bili_jct" to "token"), "42")
        // 写这句话的不是现在登录的人
        assertEquals(ErrorKind.LOGIN_REQUIRED, assertFailsWith<NeriException> { source.send(video, "好听", null, null, "41") }.kind)
        assertEquals(ErrorKind.LOGIN_REQUIRED, assertFailsWith<NeriException> { source.setLiked(video, "11", true, "41") }.kind)
        assertTrue(http.requests.isEmpty())
        source.send(video, "好听 & 喜欢", rootId = "11", parentId = null, userId = "42")
        assertEquals(
            "type=1&oid=170001&message=%E5%A5%BD%E5%90%AC%20%26%20%E5%96%9C%E6%AC%A2&root=11&parent=11&plat=1&csrf=token",
            http.requests.single().body?.decodeToString()
        )
    }

    @Test
    fun neteaseCommentsAreCheckedOnceAndNeverSentWithoutAnAccount() = runTest {
        val http = FakeHttp { request ->
            when {
                "/comments/add" in request.url -> """{"code":200,"comment":{"commentId":7,"content":"好听","user":{"nickname":"我"}}}"""
                else -> """{"code":200}"""
            }
        }
        val transport = NeteaseTransport(http)
        var login: NeteaseLogin? = null
        val source = SongComments(NeteaseComments(transport) { login }, BiliComments(BiliApi(http)))
        var asked = 0
        var token: String? = "checked"
        source.useGuard(object : NeteaseGuard {
            override fun token(userAgent: String?, done: (String?) -> Unit) { asked++; done(token) }
        })
        assertEquals(ErrorKind.LOGIN_REQUIRED, assertFailsWith<NeriException> { source.send(song("1"), "好听", null, null, "42") }.kind)

        transport.setCookies(mapOf("MUSIC_U" to "u", "__csrf" to "c"))
        login = NeteaseLogin(42, checkNotNull(transport.pin()))
        // 写这句话的不是现在登录的人
        assertEquals(ErrorKind.LOGIN_REQUIRED, assertFailsWith<NeriException> { source.send(song("1"), "好听", null, null, "41") }.kind)
        assertEquals(ErrorKind.LOGIN_REQUIRED, assertFailsWith<NeriException> { source.setLiked(song("1"), "7", true, "41") }.kind)
        assertEquals(0, asked)
        assertTrue(http.requests.isEmpty())

        assertEquals("好听", source.send(song("1"), "好听", null, null, "42")?.text)
        source.send(song("1"), "是的", rootId = "7", parentId = null, userId = "42")
        source.setLiked(song("1"), "7", liked = false, userId = "42")
        assertEquals(3, asked)
        assertEquals(
            listOf("/weapi/resource/comments/add", "/weapi/v1/resource/comments/reply", "/weapi/v1/comment/unlike"),
            http.requests.map { it.url.substringAfter("music.163.com").substringBefore('?') }
        )
        // 校验没过就不发，免得白白触发风控
        token = null
        assertEquals(ErrorKind.BAD_RESPONSE, assertFailsWith<NeriException> { source.setLiked(song("1"), "7", liked = true, userId = "42") }.kind)
        assertEquals(3, http.requests.size)
    }

    @Test
    fun localSongsHaveNoComments() = runTest {
        val source = comments(FakeHttp { "{}" })
        assertFalse(source.isAvailable(song("a.mp3", platform = Platform.LOCAL)))
        assertEquals(ErrorKind.UNAVAILABLE, assertFailsWith<NeriException> { source.page(song("a.mp3", platform = Platform.LOCAL), CommentSort.HOT, 1, null) }.kind)
    }
}
