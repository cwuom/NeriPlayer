package moe.ouom.neriplayer.platform.lyrics

import java.io.IOException
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.common.coroutines.LoadFailure
import moe.ouom.neriplayer.data.model.lyrics.kugou.KugouSongSearchResult
import moe.ouom.neriplayer.platform.lyrics.api.client.AmllTtmlClient
import moe.ouom.neriplayer.platform.lyrics.api.client.KugouLyricsClient
import moe.ouom.neriplayer.platform.lyrics.api.client.LrcLibClient
import moe.ouom.neriplayer.platform.lyrics.repository.AmllLyricsRepository
import moe.ouom.neriplayer.platform.lyrics.repository.AmllLyricsResolver
import moe.ouom.neriplayer.platform.lyrics.repository.KugouLyricsRepository
import moe.ouom.neriplayer.platform.lyrics.repository.LrcLibLyricsRepository
import moe.ouom.neriplayer.platform.search.api.client.QQMusicSearchApi
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** 各家歌词都把读不到当作没有，这里看它们有没有另外说一声 */
class LyricSourceFailureTest {
    private var answer: (Request) -> Pair<Int, String> = { throw IOException("offline") }
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val (code, body) = answer(chain.request())
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(code).message("fixture").body(body.toResponseBody()).build()
    }.build()
    private val lrcLib = LrcLibLyricsRepository(LrcLibClient(client))
    private val kugou = KugouLyricsRepository(KugouLyricsClient(client))
    private val amll = AmllLyricsRepository(AmllTtmlClient(client, baseUrl = "https://amll.test/"))
    private val qqMusic = QQMusicSearchApi(client, retryBackoffMs = 0L)
    private val lookups = mapOf<String, suspend () -> Any?>(
        "LRCLIB" to { lrcLib.getLyrics("Signal", "Artist", 180L) },
        "LRCLIB search" to { lrcLib.searchLyrics("Signal", "Artist", 180L) },
        "LRCLIB candidates" to { lrcLib.searchLyricsCandidates("Signal").ifEmpty { null } },
        "Kugou search" to { kugou.searchSongs("Signal").ifEmpty { null } },
        "Kugou lyrics" to { kugou.getBestLyrics(KugouSongSearchResult("k1", "hash", "Signal", "Artist", "Album", 180_000L)) },
        "AMLL" to { AmllLyricsResolver.loadRawByMetadata("Signal", "Artist", 180_000L, amll, requireDurationMatch = false) }
    )

    @After
    fun closeClient() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    @Test
    fun `a source that cannot be reached or is too busy says so`() = runTest {
        assertEquals(lookups.keys, failing())
        for (code in listOf(429, 503)) {
            answer = { code to "busy" }
            assertEquals("HTTP $code", lookups.keys, failing())
        }
        answer = { 200 to "<html>portal</html>" }
        assertEquals("an answer that cannot be read", lookups.keys, failing())
    }

    @Test
    fun `a source that does not know the song has answered`() = runTest {
        answer = { 404 to "TrackNotFound" }
        assertEquals(emptySet<String>(), failing())

        answer = { request ->
            val isList = request.url.host == "amll.test" || request.url.encodedPath == "/api/search" && request.url.host == "lrclib.net"
            200 to if (isList) "[]" else "{}"
        }
        assertEquals(emptySet<String>(), failing())
    }

    @Test
    fun `lyrics that were found but could not be fetched are missing`() = runTest {
        answer = { request ->
            if (request.url.encodedPath == "/api/search-lyrics") 200 to """[{"file":"a.ttml","title":"Signal","artists":["Artist"]}]""" else 503 to "busy"
        }
        assertEquals(setOf("AMLL"), failing(setOf("AMLL")))
    }

    @Test
    fun `QQ Music says when its lyrics could not be read`() = runTest {
        assertEquals(true, LoadFailure.attempt { qqMusic.getNativeLyrics("mid") }.hasFailed)

        answer = { 200 to """{"req":{"code":0}}""" }
        assertEquals(false, LoadFailure.attempt { qqMusic.getNativeLyrics("mid") }.hasFailed)
    }

    /** 哪几家没读到。结果还是和没有歌词一样 */
    private suspend fun failing(names: Set<String> = lookups.keys): Set<String> = lookups.filterKeys(names::contains).filterValues { lookup ->
        LoadFailure.attempt(lookup).also { assertEquals(null, it.result) }.hasFailed
    }.keys
}
