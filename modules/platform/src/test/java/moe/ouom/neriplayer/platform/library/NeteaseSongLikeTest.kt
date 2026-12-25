package moe.ouom.neriplayer.platform.library

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.spy

class NeteaseSongLikeTest {
    private val like = "/eapi/radio/like"
    private val webLike = "/weapi/radio/like"
    private val add = "/weapi/playlist/manipulate/tracks"
    private val needsVerification = """{"code":524,"message":"当前环境异常，已取消喜欢"}"""
    private val answers = mutableMapOf(like to needsVerification, webLike to needsVerification, add to """{"code":200}""")
    private val requests = mutableListOf<String>()
    private var likeStatus = 200
    private var whileLiking: () -> Unit = {}
    private var whileAdding: () -> Unit = {}
    private var tokenCalls = 0
    private var token: () -> String = { "test-check-token" }
    private var likedPlaylist: () -> String = { """{"code":200,"playlistId":91}""" }
    private val client = spy(NeteaseClient { tokenCalls += 1; token() }).also {
        doAnswer { likedPlaylist() }.`when`(it).getLikedPlaylistId(0L)
        signIn(it, "test-account")
    }

    @Test
    fun `an accepted like needs no verification`() = runBlocking {
        answers[like] = """{"code":200}"""

        like(4L)
        assertEquals(listOf(like), requests)
        assertEquals(0, tokenCalls)
    }

    @Test
    fun `the web endpoint still likes a song the desktop client was refused`() = runBlocking {
        for (refusal in listOf(needsVerification, """{"code":-460,"message":"检测到您的网络环境存在风险"}""")) {
            requests.clear()
            answers[like] = refusal
            answers[webLike] = """{"code":200}"""

            like(4L)
            assertEquals(refusal, listOf(like, webLike), requests)
        }
        assertEquals(0, tokenCalls)
    }

    @Test
    fun `the web endpoint takes over when the desktop one answers with an HTTP refusal`() = runBlocking {
        for (status in listOf(400, 403, 404)) {
            requests.clear()
            likeStatus = status
            answers[webLike] = """{"code":200}"""

            like(4L)
            assertEquals("$status", listOf(like, webLike), requests)
        }
    }

    @Test
    fun `the web endpoint takes over when the desktop one cannot be reached`() = runBlocking {
        answers[webLike] = """{"code":200}"""
        for (unreachable in listOf(UnknownHostException("interface.music.163.com"), ConnectException("refused"))) {
            requests.clear()
            whileLiking = { throw unreachable }

            like(4L)
            assertEquals("$unreachable", listOf(like, webLike), requests)
        }
    }

    @Test
    fun `a like that broke off on the way is not sent to the web endpoint`() {
        val reconnectFailed = ConnectException("refused").apply { addSuppressed(IOException("stream was reset")) }
        for (brokenOff in listOf(SocketTimeoutException("timeout"), reconnectFailed)) {
            whileLiking = { throw brokenOff }

            assertThrows(IOException::class.java) { runBlocking { like(4L) } }
        }
        assertEquals(List(2) { like }, requests)
    }

    @Test
    fun `a refused like is not sent to the web endpoint after the account changed`() {
        whileLiking = { signIn(client, "other-account") }

        assertThrows(IllegalStateException::class.java) { runBlocking { like(4L) } }
        assertEquals("the old account must not be changed", listOf(like), requests)
    }

    @Test
    fun `a like that may already be saved is not sent again`() {
        for (unreadable in listOf("not json", "{}")) {
            answers[like] = unreadable
            assertThrows(Exception::class.java) { runBlocking { like(4L) } }
        }
        for (status in listOf(302, 429, 500)) {
            likeStatus = status
            assertThrows(IOException::class.java) { runBlocking { like(4L) } }
        }
        assertEquals(List(5) { like }, requests)
    }

    @Test
    fun `a song that is already liked is never sent to the web endpoint`() = runBlocking {
        answers[like] = """{"code":502}"""

        like(4L)
        assertEquals("a refusal there would take the like back", listOf(like), requests)
    }

    @Test
    fun `a like that needs verification is added to the liked playlist with a token`() = runBlocking {
        like(4L)
        assertEquals(listOf(like, webLike, add), requests)
        assertEquals(1, tokenCalls)
    }

    @Test
    fun `a song already in the liked playlist counts as liked`() = runBlocking {
        answers[add] = """{"code":502,"message":"歌单内歌曲重复"}"""

        like(4L)
        assertEquals(listOf(like, webLike, add), requests)
    }

    @Test
    fun `a refused verified request reports its own reason and is not repeated`() {
        answers[add] = """{"code":505,"message":"歌单已满"}"""

        assertRefused(505, "歌单已满")
        assertEquals(listOf(like, webLike, add), requests)
    }

    @Test
    fun `an answer without a code is a failure`() {
        answers[add] = "{}"

        assertThrows(IOException::class.java) { runBlocking { like(4L) } }
    }

    @Test
    fun `the first refusal is kept when the token or the playlist is unavailable`() {
        token = { "" }
        assertRefused(524, "当前环境异常，已取消喜欢")
        token = { throw IOException("verification unavailable") }
        assertRefused(524, "当前环境异常，已取消喜欢")
        likedPlaylist = { """{"code":503}""" }
        assertRefused(524, "当前环境异常，已取消喜欢")
        assertEquals(listOf(like, webLike, like, webLike, like, webLike), requests)
    }

    @Test
    fun `other refusals are not followed by another request`() {
        answers[like] = """{"code":405,"message":"操作频繁，请稍候再试"}"""

        assertRefused(405, "操作频繁，请稍候再试")
        assertEquals(listOf(like), requests)
        assertEquals(0, tokenCalls)
    }

    @Test
    fun `nothing is added after the account changed`() {
        token = { signIn(client, "other-account"); "test-check-token" }
        assertThrows(IllegalStateException::class.java) { runBlocking { like(4L) } }

        likedPlaylist = { signIn(client, "third-account"); """{"code":200,"playlistId":91}""" }
        assertThrows(IllegalStateException::class.java) { runBlocking { like(4L) } }
        assertEquals(listOf(like, webLike, like, webLike), requests)
    }

    @Test
    fun `an answer that arrives after the account changed is not a success`() {
        whileAdding = { signIn(client, "other-account") }

        assertThrows(IllegalStateException::class.java) { runBlocking { like(4L) } }
        assertEquals(listOf(like, webLike, add), requests)
    }

    private suspend fun like(songId: Long) =
        likeNeteaseSong(client, checkNotNull(client.openFavoriteSession()), songId)

    private fun assertRefused(code: Int, message: String?) {
        val error = assertThrows(NeteaseApiException::class.java) { runBlocking { like(4L) } }
        assertEquals(code, error.code)
        assertEquals(message, error.serverMessage)
    }

    private fun signIn(client: NeteaseClient, account: String) {
        client.setPersistedCookies(mapOf("MUSIC_U" to account, "__csrf" to "test-csrf"))
        val session = client.sessionStoreForTest().currentSession()
        session.setOkHttpClientForTest(session.okHttpClient.newBuilder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            requests += path
            if (path == like) whileLiking()
            if (path == add) whileAdding()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(if (path == like) likeStatus else 200)
                .message("OK")
                .body(answers.getValue(path).toResponseBody("application/json".toMediaType()))
                .build()
        }.build())
    }
}
