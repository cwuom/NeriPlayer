package moe.ouom.neriplayer.platform.search.api.client

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.music.MusicPlatform
import moe.ouom.neriplayer.platform.lyrics.LyricLoadFailure
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseRiskControlException
import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseAbroadCipherTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

class CloudMusicSearchApiTest {
    private val netease = mock(NeteaseClient::class.java)
    private val requests = CopyOnWriteArrayList<Request>()
    private var lyricStatus = 200
    private var detailStatus = 200
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests += request
        val detail = request.url.encodedPath.contains("detail")
        val body = if (detail) {
            """{"songs":[{"name":"Signal","artists":[{"name":"Artist"}],"album":{"name":"Album","picUrl":null}}]}"""
        } else {
            """{"lrc":{"lyric":"[00:01.000]line"},"tlyric":{"lyric":"[00:01.000]译文"}}"""
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(if (detail) detailStatus else lyricStatus).message("fixture")
            .body(body.toResponseBody()).build()
    }.build()

    @After
    fun closeClient() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    @Test
    fun `details use injected transport and read cookies for each request`() = runTest {
        `when`(netease.getCookies()).thenReturn(mapOf("fixture" to "one"), mapOf("fixture" to "two"))
        val result = CloudMusicSearchApi(netease, client, debugLogging = true).getSongInfo("12")
        assertEquals("Signal", result.songName)
        assertEquals("[00:01.000]line", result.lyric)
        assertEquals("[00:01.000]译文", result.translatedLyric)
        assertEquals(listOf("fixture=one", "fixture=two"), requests.map { it.header("Cookie") })
    }

    @Test
    fun `metadata only lookup sends one detail request without fetching lyrics`() = runTest {
        `when`(netease.getCookies()).thenReturn(emptyMap())

        val result = CloudMusicSearchApi(netease, client).getSongMetadataOnly("12")

        assertEquals("Signal", result.songName)
        assertNull(result.lyric)
        assertNull(result.translatedLyric)
        assertEquals(1, requests.size)
        assertEquals("/api/song/detail/", requests.single().url.encodedPath)
    }

    @Test
    fun `lyric failure preserves song details`() = runTest {
        `when`(netease.getCookies()).thenReturn(emptyMap())
        lyricStatus = 503
        val attempt = LyricLoadFailure.attempt { CloudMusicSearchApi(netease, client).getSongInfo("12") }
        val result = attempt.result
        assertTrue("whoever wants the lyrics can tell", attempt.hasFailed)
        assertEquals("Signal", result.songName)
        assertNull(result.lyric)
        assertNull(result.translatedLyric)
    }

    @Test
    fun `detail failure propagates without lyric request`() {
        `when`(netease.getCookies()).thenReturn(emptyMap())
        detailStatus = 503
        assertThrows(IOException::class.java) {
            runTest { CloudMusicSearchApi(netease, client).getSongInfo("12") }
        }
        assertEquals(1, requests.size)
    }

    @Test
    fun `search decrypts results returned to overseas networks`() = runTest {
        val songs = CloudMusicSearchApi(
            neteaseWithSearchResponse("""{"result":"${NeteaseAbroadCipherTest.ABROAD_CIPHER}","code":200,"abroad":true}"""),
            client
        ).search("晴天", page = 1)

        assertEquals(1, songs.size)
        assertEquals("186001", songs.single().id)
        assertEquals("周杰伦", songs.single().singer)
        assertEquals("4:29", songs.single().duration)
        assertEquals(MusicPlatform.CLOUD_MUSIC, songs.single().source)
    }

    @Test
    fun `search reports risk control instead of an empty list`() {
        val api = CloudMusicSearchApi(
            neteaseWithSearchResponse("""{"code":-462,"data":{"blockText":"blocked"}}"""),
            client
        )

        val failure = assertThrows(NeteaseRiskControlException::class.java) {
            runBlocking { api.search("晴天", page = 1) }
        }

        assertEquals(-462, failure.code)
        assertEquals("blocked", failure.serverMessage)
    }

    private fun neteaseWithSearchResponse(body: String): NeteaseClient {
        val real = NeteaseClient { error("Comment token is outside this test") }
        real.sessionStoreForTest().currentSession().setOkHttpClientForTest(
            OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("fixture").body(body.toResponseBody()).build()
            }.build()
        )
        return real
    }
}
