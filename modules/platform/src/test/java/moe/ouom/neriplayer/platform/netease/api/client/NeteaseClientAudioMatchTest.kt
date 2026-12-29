package moe.ouom.neriplayer.platform.netease.api.client

import kotlinx.coroutines.runBlocking
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class NeteaseClientAudioMatchTest {

    @Test
    fun `the fingerprint is posted as a plain form without the account`() = runBlocking {
        val body = """{"code":200,"data":{"type":0}}"""
        val requests = mutableListOf<Request>()

        assertEquals(body, client(body, requests).matchAudioCancellable("a+b/c=", seconds = 6))

        val request = requests.single()
        assertEquals("https://interface.music.163.com/api/music/audio/match", request.url.toString())
        assertNull(request.header("Cookie"))
        val form = request.body as FormBody
        val fields = (0 until form.size).associate { form.name(it) to form.value(it) }
        assertEquals("a+b/c=", fields["rawdata"])
        assertEquals("6", fields["duration"])
        assertEquals("shazam_v2", fields["algorithmCode"])
        assertEquals("1", fields["decrypt"])
        assertEquals(36, fields.getValue("sessionId").length)
    }

    @Test
    fun `being limited is reported instead of looking like no result`() {
        val client = client("""{"code":406,"message":"操作频繁，请稍候再试"}""", mutableListOf())

        assertThrows(NeteaseThrottledException::class.java) {
            runBlocking { client.matchAudioCancellable("fingerprint", seconds = 6) }
        }
    }

    @Test
    fun `a limit set in front of the service is the same limit`() {
        val client = client("<html>Too Many Requests</html>", mutableListOf(), status = 429)

        assertThrows(NeteaseThrottledException::class.java) {
            runBlocking { client.matchAudioCancellable("fingerprint", seconds = 6) }
        }
    }

    private fun client(body: String, requests: MutableList<Request>, status: Int = 200): NeteaseClient {
        val client = NeteaseClient { error("Comment token is outside this test") }
        client.setPersistedCookies(mapOf("MUSIC_U" to "signed-in"))
        val session = client.sessionStoreForTest().currentSession()
        session.setOkHttpClientForTest(session.okHttpClient.newBuilder().addInterceptor { chain ->
            assertSame("the session jar would add the account", CookieJar.NO_COOKIES, chain.cookieJar)
            requests += chain.request()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build())
        return client
    }
}
