package moe.ouom.neriplayer.platform.netease.api.auth

import java.io.IOException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseQrLoginChannel
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseYdDeviceSnapshot
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val WEB_UNIKEY = "/weapi/login/qrcode/unikey"
private const val WEB_CHECK = "/weapi/login/qrcode/client/login"
private const val APP_UNIKEY = "/eapi/login/qrcode/unikey"
private const val APP_CHECK = "/eapi/login/qrcode/client/login"
private const val ACCOUNT = "/weapi/w/nuser/account/get"

class NeteaseQrLoginSessionIsolationTest {

    @Test
    fun `a web unikey reply that is not JSON falls back to the app channel`() = runBlocking<Unit> {
        val server = FakeServer(
            WEB_UNIKEY to { Reply("<html>blocked</html>") },
            APP_UNIKEY to { Reply("""{"code":200,"unikey":"app-key"}""") }
        )

        val session = server.newClient().createSession(NeteaseQrLoginChannel.WEB)

        assertEquals(NeteaseQrLoginChannel.APP, session.channel)
        assertEquals("app-key", session.key)
        assertEquals(listOf(WEB_UNIKEY, APP_UNIKEY), server.paths)
    }

    @Test
    fun `a rejected channel is not used as the fallback`() = runBlocking<Unit> {
        val server = FakeServer(
            APP_UNIKEY to { throw IOException("offline") },
            WEB_UNIKEY to { Reply("""{"code":200,"unikey":"web-key"}""") }
        )
        val client = server.newClient()

        assertThrows(IOException::class.java) {
            runBlocking {
                client.createSession(NeteaseQrLoginChannel.APP, excluded = setOf(NeteaseQrLoginChannel.WEB))
            }
        }

        assertEquals(listOf(APP_UNIKEY), server.paths)
    }

    @Test
    fun `the first code still falls back in both directions`() = runBlocking<Unit> {
        val server = FakeServer(
            APP_UNIKEY to { throw IOException("offline") },
            WEB_UNIKEY to { Reply("""{"code":200,"unikey":"web-key"}""") }
        )

        val session = server.newClient().createSession(NeteaseQrLoginChannel.APP)

        assertEquals(NeteaseQrLoginChannel.WEB, session.channel)
    }

    @Test
    fun `the web channel is skipped without a device token only while another channel is left`() = runBlocking<Unit> {
        val server = FakeServer(
            WEB_UNIKEY to { Reply("""{"code":200,"unikey":"web-key"}""") },
            APP_UNIKEY to { Reply("""{"code":200,"unikey":"app-key"}""") }
        )
        val client = server.newClient(snapshot = NeteaseYdDeviceSnapshot())

        assertEquals(NeteaseQrLoginChannel.APP, client.createSession(NeteaseQrLoginChannel.WEB).channel)
        assertEquals(
            NeteaseQrLoginChannel.WEB,
            client.createSession(NeteaseQrLoginChannel.WEB, excluded = setOf(NeteaseQrLoginChannel.APP)).channel
        )
    }

    @Test
    fun `a credential confirmed for one code never shows up in another code`() = runBlocking<Unit> {
        var keys = 0
        val server = FakeServer(
            WEB_UNIKEY to { Reply("""{"code":200,"unikey":"key-${++keys}"}""") },
            ACCOUNT to { Reply("""{"code":301}""") }
        )
        val client = server.newClient()
        val first = client.createSession()
        val second = client.createSession()

        // 第一张码确认登录并带回了凭据
        server.routes[WEB_CHECK] = { Reply("""{"code":803}""", refreshToken = "credential-of-first") }
        assertEquals("credential-of-first", client.checkLogin(first).cookies["MUSIC_U"])

        // 第二张码也返回确认，但这次没带凭据：不能把第一张码的凭据当成它的
        server.routes[WEB_CHECK] = { Reply("""{"code":803}""") }
        val result = client.checkLogin(second)

        assertEquals(803, result.code)
        assertNull(result.cookies["MUSIC_U"])
    }

    @Test
    fun `only the cookies seeded with the code are carried across a page recreation`() = runBlocking<Unit> {
        val server = FakeServer(
            APP_UNIKEY to { Reply("""{"code":200,"unikey":"app-key"}""") },
            APP_CHECK to { Reply("""{"code":801}""") }
        )
        val origin = server.newClient()
        val created = origin.createSession(NeteaseQrLoginChannel.APP)
        val seeded = origin.restorableCookies(created)
        assertEquals(created.seedCookieKeys, seeded.keys)
        assertTrue(seeded.getValue("deviceId").isNotBlank())

        val recreated = server.newClient()
        val restored = recreated.restoreSession(
            created,
            seeded + mapOf("NMTID" to "set-by-server", "MUSIC_U" to "must-not-come-back")
        )

        assertTrue(restored)
        assertEquals(seeded, recreated.restorableCookies(created))
        assertEquals(801, recreated.checkLogin(created).code)
    }

    @Test
    fun `an app code saved without its device id is not resumed`() = runBlocking<Unit> {
        val server = FakeServer(APP_UNIKEY to { Reply("""{"code":200,"unikey":"app-key"}""") })
        val session = server.newClient().createSession(NeteaseQrLoginChannel.APP)

        assertFalse(server.newClient().restoreSession(session, emptyMap()))
    }

    @Test
    fun `a web code resumes with the device cookies it was created with`() = runBlocking<Unit> {
        val server = FakeServer(
            WEB_UNIKEY to { Reply("""{"code":200,"unikey":"web-key"}""") },
            WEB_CHECK to { Reply("""{"code":802}""") }
        )
        val origin = server.newClient(
            snapshot = NeteaseYdDeviceSnapshot(
                token = "yd-token",
                cookies = mapOf("NMTID" to "device", "MUSIC_U" to "stale-webview-login")
            )
        )
        val session = origin.createSession()
        val seeded = origin.restorableCookies(session)
        assertEquals(mapOf("NMTID" to "device"), seeded)

        val recreated = server.newClient()
        assertTrue(recreated.restoreSession(session, seeded))
        assertEquals(802, recreated.checkLogin(session).code)
    }

    @Test
    fun `a code dropped by reset fails as a request error instead of reusing another code`() = runBlocking<Unit> {
        val server = FakeServer(WEB_UNIKEY to { Reply("""{"code":200,"unikey":"web-key"}""") })
        val client = server.newClient()
        val session = client.createSession()

        client.reset()

        assertThrows(IOException::class.java) { client.checkLogin(session) }
        assertEquals(listOf(WEB_UNIKEY), server.paths)
    }

    private class Reply(val body: String, val refreshToken: String? = null)

    private class FakeServer(vararg initial: Pair<String, () -> Reply>) {
        val routes = linkedMapOf(*initial)
        val paths = mutableListOf<String>()
        private val http: OkHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                val path = request.url.encodedPath
                paths += path
                val reply = (routes[path] ?: error("unexpected $path"))()
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .apply { reply.refreshToken?.let { header("x-refresh-token", it) } }
                    .body(reply.body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        fun newClient(
            snapshot: NeteaseYdDeviceSnapshot = NeteaseYdDeviceSnapshot(
                token = "yd-token",
                cookies = mapOf("NMTID" to "device")
            )
        ) = NeteaseQrLoginClient(NeteaseWebLoginTransport(http)) { snapshot }
    }
}
