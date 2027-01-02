package moe.ouom.neriplayer.platform.netease.api.client

import java.io.IOException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseAbroadCipherTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseApiErrorsTest {

    @Test
    fun `risk control falls back to the block text`() {
        val failure = neteaseApiFailureOrNull(JSONObject(riskBody("https://st.music.163.com/encrypt-pages?verifyId=1")))

        failure as NeteaseRiskControlException
        assertEquals(-462, failure.code)
        assertEquals("验证成功后，可进行下一步操作哦~", failure.serverMessage)
    }

    @Test
    fun `classifies throttling and other business codes`() {
        val throttled = neteaseApiFailureOrNull(JSONObject("""{"code":405,"message":"操作频繁"}"""))
        val generic = neteaseApiFailureOrNull(JSONObject("""{"code":50000005}"""))

        assertTrue(throttled is NeteaseThrottledException)
        assertEquals("操作频繁", throttled?.serverMessage)
        assertFalse(generic is NeteaseRiskControlException || generic is NeteaseThrottledException)
        assertEquals(50000005, generic?.code)
        assertNull(generic?.serverMessage)
    }

    @Test
    fun `risk control codes are recognised without a response body`() {
        assertTrue(isNeteaseRiskControlCode(-462))
        assertTrue(isNeteaseRiskControlCode(-444))
        assertFalse(isNeteaseRiskControlCode(405))
        assertFalse(isNeteaseRiskControlCode(200))
    }

    @Test
    fun `a playlist that is gone does not stop the others`() {
        assertFalse(IOException("HTTP 404").isNeteaseRefusal())
        assertTrue(IOException("HTTP 403").isNeteaseRefusal())
        assertFalse(IOException("timeout").isNeteaseRefusal())
    }

    @Test
    fun `success and responses without a code are not failures`() {
        assertNull(neteaseApiFailureOrNull(JSONObject("""{"code":200,"result":{}}""")))
        assertNull(neteaseApiFailureOrNull(JSONObject("""{"result":{"songs":[]}}""")))
    }

    @Test
    fun `abroad search results are decrypted in place`() {
        val raw = """{"result":"${NeteaseAbroadCipherTest.ABROAD_CIPHER}","code":200,"abroad":true}"""

        val decoded = JSONObject(decodeNeteaseAbroadSearchResponse(raw))

        assertEquals(200, decoded.getInt("code"))
        assertEquals("晴天", decoded.getJSONObject("result").getJSONArray("songs").getJSONObject(0).getString("name"))
        assertEquals(1, decoded.getJSONObject("result").getInt("songCount"))
    }

    @Test
    fun `hex results are decrypted even when the abroad flag is missing`() {
        val raw = """{"result":"${NeteaseAbroadCipherTest.ABROAD_CIPHER}","code":200}"""

        val decoded = JSONObject(decodeNeteaseAbroadSearchResponse(raw))

        assertEquals(1, decoded.getJSONObject("result").getInt("songCount"))
    }

    @Test
    fun `ordinary responses pass through untouched`() {
        listOf(
            """{"code":200,"result":{"songs":[]}}""",
            """{"code":200,"result":"not encrypted"}""",
            """{"code":-462,"data":{}}""",
            "<html>gateway</html>"
        ).forEach { raw -> assertEquals(raw, decodeNeteaseAbroadSearchResponse(raw)) }
    }

    @Test
    fun `risk control is reported before any abroad payload is decrypted`() {
        val raw = """{"code":-462,"abroad":true,"result":"abcd","data":{"blockText":"blocked"}}"""

        assertEquals(raw, decodeNeteaseAbroadSearchResponse(raw))
        assertTrue(neteaseApiFailureOrNull(JSONObject(raw)) is NeteaseRiskControlException)
    }

    @Test
    fun `broken abroad payload surfaces as an error instead of an empty result`() {
        assertThrows(IOException::class.java) {
            decodeNeteaseAbroadSearchResponse("""{"code":200,"abroad":true,"result":"abcd"}""")
        }
    }

    @Test
    fun `client search methods return the decrypted structure`() {
        val requests = mutableListOf<Request>()
        val client = searchClient(requests) { ABROAD_SEARCH_BODY }

        val blocking = JSONObject(client.searchSongs("晴天", limit = 20, offset = 40, usePersistedCookies = false))
        val cancellable = JSONObject(runBlocking { client.searchSongsCancellable("晴天", usePersistedCookies = false) })

        listOf(blocking, cancellable).forEach(::assertDecodedSearch)
        assertEquals(listOf(WEB_SEARCH_PATH, WEB_SEARCH_PATH), requests.map { it.url.encodedPath })
    }

    @Test
    fun `web search that requires login falls back to the PC search`() {
        val requests = mutableListOf<Request>()
        val client = searchClient(requests) { path -> if (path == WEB_SEARCH_PATH) LOGIN_REQUIRED_BODY else ABROAD_SEARCH_BODY }

        val blocking = JSONObject(client.searchSongs("晴天", usePersistedCookies = false))
        val cancellable = JSONObject(runBlocking { client.searchSongsCancellable("晴天", usePersistedCookies = false) })

        listOf(blocking, cancellable).forEach(::assertDecodedSearch)
        assertEquals(
            listOf(WEB_SEARCH_PATH, PC_SEARCH_PATH, WEB_SEARCH_PATH, PC_SEARCH_PATH),
            requests.map { it.url.encodedPath }
        )
    }

    @Test
    fun `only the login required code switches to the PC search`() {
        val requests = mutableListOf<Request>()
        val client = searchClient(requests) { riskBody("https://st.music.163.com/encrypt-pages?verifyId=2") }

        assertEquals(-462, JSONObject(client.searchSongs("晴天", usePersistedCookies = false)).getInt("code"))
        assertThrows(NeteaseRiskControlException::class.java) {
            runBlocking { client.searchSongsCancellable("晴天", usePersistedCookies = false) }
        }
        assertEquals(listOf(WEB_SEARCH_PATH, WEB_SEARCH_PATH), requests.map { it.url.encodedPath })
        assertFalse(isNeteaseWebSearchLoginRequired("<html>gateway</html>"))
    }

    @Test
    fun `a PC search that also requires login is an error, not an empty result`() {
        val client = searchClient(mutableListOf()) { LOGIN_REQUIRED_BODY }

        val error = assertThrows(NeteaseApiException::class.java) {
            runBlocking { client.searchSongsCancellable("晴天", usePersistedCookies = false) }
        }

        assertEquals(50000005, error.code)
    }

    @Test
    fun `search params keep the web cloudsearch contract`() {
        assertEquals(
            mapOf("s" to "晴天", "type" to "1000", "limit" to "20", "offset" to "40", "total" to "true"),
            buildNeteaseSearchParams("晴天", limit = 20, offset = 40, type = 1000)
        )
    }

    private fun searchClient(requests: MutableList<Request>, body: (path: String) -> String): NeteaseClient {
        val client = NeteaseClient { error("Comment token is outside this test") }
        client.sessionStoreForTest().currentSession().setOkHttpClientForTest(
            OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                requests += request
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body(request.url.encodedPath).toResponseBody("application/json".toMediaType()))
                    .build()
            }.build()
        )
        return client
    }

    private fun assertDecodedSearch(decoded: JSONObject) {
        assertEquals(186001L, decoded.getJSONObject("result").getJSONArray("songs").getJSONObject(0).getLong("id"))
    }

    private companion object {
        const val WEB_SEARCH_PATH = "/weapi/cloudsearch/get/web"
        const val PC_SEARCH_PATH = "/eapi/cloudsearch/pc"
        const val LOGIN_REQUIRED_BODY = """{"code":50000005}"""
        val ABROAD_SEARCH_BODY = """{"result":"${NeteaseAbroadCipherTest.ABROAD_CIPHER}","code":200,"abroad":true}"""
    }

    private fun riskBody(url: String): String = JSONObject()
        .put("code", -462)
        .put(
            "data",
            JSONObject()
                .put("blockText", "验证成功后，可进行下一步操作哦~\t")
                .put("url", url)
        )
        .toString()
}
