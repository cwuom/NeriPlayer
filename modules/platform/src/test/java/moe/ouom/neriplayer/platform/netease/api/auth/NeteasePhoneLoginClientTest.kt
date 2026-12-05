package moe.ouom.neriplayer.platform.netease.api.auth

import java.io.IOException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.netease.auth.NeteaseYdDeviceSnapshot
import moe.ouom.neriplayer.platform.netease.api.crypto.NeteaseCrypto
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

class NeteasePhoneLoginClientTest {

    @Test
    fun `phone numbers are validated per country code`() {
        assertEquals(NeteasePhoneNumber("86", "13800138000"), NeteasePhoneNumber.parseOrNull("", "138 0013-8000"))
        assertEquals(NeteasePhoneNumber("852", "61234567"), NeteasePhoneNumber.parseOrNull("+852", "61234567"))
        assertNull(NeteasePhoneNumber.parseOrNull("86", "1380013800"))
        assertNull(NeteasePhoneNumber.parseOrNull("86", "23800138000"))
        assertNull(NeteasePhoneNumber.parseOrNull("86", "1380013800a"))
        assertNull(NeteasePhoneNumber.parseOrNull("12345", "61234567"))
        assertEquals("138****8000", NeteasePhoneNumber("86", "13800138000").masked)
        assertEquals("****67", NeteasePhoneNumber("852", "1234567").masked)
        assertEquals("****", NeteasePhoneNumber("1", "123").masked)
    }

    @Test
    fun `login params follow the web forms`() {
        val mainland = NeteasePhoneNumber("86", "13800138000")
        val overseas = NeteasePhoneNumber("852", "61234567")

        assertEquals(
            mapOf("phone" to "13800138000", "countrycode" to "86", "captcha" to "1234", "rememberLogin" to "true"),
            buildNeteaseSmsLoginParams(mainland, " 1234 ")
        )
        val password = buildNeteasePasswordLoginParams(mainland, "secret")
        assertEquals(NeteaseCrypto.md5Hex("secret"), password["password"])
        assertFalse(password.containsKey("countrycode"))
        assertFalse(password.values.contains("secret"))
        assertEquals("852", buildNeteasePasswordLoginParams(overseas, "secret")["countrycode"])
    }

    @Test
    fun `failures are split into risk control, verification and plain rejection`() {
        val waf = classifyNeteasePhoneLoginFailure(
            JSONObject("""{"code":-462,"data":{"url":"https://st.music.163.com/encrypt-pages?id=1","blockText":"请验证"}}""")
        )
        val secondVerify = classifyNeteasePhoneLoginFailure(
            JSONObject("""{"code":8821,"message":"需要行为验证码验证","redirectUrl":"https://evil.example/"}""")
        )
        val wrongCode = classifyNeteasePhoneLoginFailure(JSONObject("""{"code":503,"message":"验证码错误"}"""))

        assertEquals(NeteasePhoneLoginResult.RiskControlled(-462), waf)
        assertEquals(NeteasePhoneLoginResult.VerificationRequired(8821, "需要行为验证码验证"), secondVerify)
        assertEquals(NeteasePhoneLoginResult.Rejected(503, "验证码错误"), wrongCode)
    }

    @Test
    fun `sms login returns verified cookies and forgets them afterwards`() = runBlocking<Unit> {
        lateinit var transport: NeteaseWebLoginTransport
        val server = FakeNeteaseServer(
            "/weapi/sms/captcha/sent" to Reply("""{"code":200}"""),
            // 应用拦截器绕过了 OkHttp 写 Cookie 的环节，这里代替 Set-Cookie 写入
            "/weapi/login/cellphone" to Reply("""{"code":200,"account":{"id":1}}""") {
                transport.seedCookieStoreFromSnapshot(mapOf("MUSIC_U" to "fresh"))
            },
            "/weapi/w/nuser/account/get" to Reply("""{"code":200,"account":{"id":1}}""")
        )
        transport = NeteaseWebLoginTransport(server.client)
        var snapshots = 0
        val client = NeteasePhoneLoginClient(transport) {
            snapshots++
            NeteaseYdDeviceSnapshot(
                token = "yd-token",
                cookies = mapOf("NMTID" to "device", "MUSIC_U" to "old-account", "__csrf" to "old-csrf")
            )
        }
        val phone = NeteasePhoneNumber("86", "13800138000")

        assertEquals(NeteasePhoneLoginResult.CodeSent, client.sendSmsCode(phone))
        val result = client.loginWithSmsCode(phone, "1234")

        result as NeteasePhoneLoginResult.Success
        assertEquals("fresh", result.cookies["MUSIC_U"])
        assertEquals("device", result.cookies["NMTID"])
        assertNull(result.cookies["__csrf"])
        assertEquals(listOf("/weapi/sms/captcha/sent", "/weapi/login/cellphone", "/weapi/w/nuser/account/get"), server.paths)
        assertTrue(server.requests.all { it.header("Origin") == "https://music.163.com" })
        assertEquals(2, snapshots)
        assertTrue(transport.currentCookies().isEmpty())
    }

    @Test
    fun `a login the account check cannot confirm is not saved`() = runBlocking<Unit> {
        lateinit var transport: NeteaseWebLoginTransport
        val server = FakeNeteaseServer(
            "/weapi/login/cellphone" to Reply("""{"code":200,"account":{"id":1}}""") {
                transport.seedCookieStoreFromSnapshot(mapOf("MUSIC_U" to "unconfirmed"))
            },
            "/weapi/w/nuser/account/get" to Reply("""{"code":301}""")
        )
        transport = NeteaseWebLoginTransport(server.client)
        val client = NeteasePhoneLoginClient(transport) { NeteaseYdDeviceSnapshot() }

        val result = client.loginWithSmsCode(NeteasePhoneNumber("86", "13800138000"), "1234")

        assertEquals(NeteasePhoneLoginResult.Rejected(200, null), result)
        // 直接校验和带凭据重试各一次，都没确认账号
        assertEquals(2, server.paths.count { it == "/weapi/w/nuser/account/get" })
        assertTrue(transport.currentCookies().isEmpty())
    }

    @Test
    fun `risk control and broken responses do not count as success`() = runBlocking<Unit> {
        val server = FakeNeteaseServer(
            "/weapi/w/login/cellphone" to Reply(
                """{"code":-462,"data":{"url":"https://st.music.163.com/encrypt-pages?id=2"}}"""
            )
        )
        val client = NeteasePhoneLoginClient(NeteaseWebLoginTransport(server.client)) {
            error("WebView unavailable")
        }
        val phone = NeteasePhoneNumber("86", "13800138000")

        val result = client.loginWithPassword(phone, "secret")
        server.replies["/weapi/w/login/cellphone"] = Reply("<html>blocked</html>")

        assertEquals(NeteasePhoneLoginResult.RiskControlled(-462), result)
        assertThrows(IOException::class.java) { runBlocking { client.loginWithPassword(phone, "secret") } }
    }

    @Test
    fun `a failed sms login does not leak its cookies into the next attempt`() = runBlocking<Unit> {
        lateinit var transport: NeteaseWebLoginTransport
        val sentCookies = mutableListOf<Map<String, String>>()
        val server = FakeNeteaseServer(
            "/weapi/login/cellphone" to Reply("<html>broken</html>") {
                sentCookies += transport.currentCookies()
                transport.seedCookieStoreFromSnapshot(mapOf("MUSIC_U" to "half-finished"))
            }
        )
        transport = NeteaseWebLoginTransport(server.client)
        val client = NeteasePhoneLoginClient(transport) { NeteaseYdDeviceSnapshot() }
        val phone = NeteasePhoneNumber("86", "13800138000")

        repeat(2) {
            assertThrows(IOException::class.java) { runBlocking { client.loginWithSmsCode(phone, "1234") } }
        }

        assertEquals(listOf(emptyMap<String, String>(), emptyMap()), sentCookies)
    }

    @Test
    fun `password login drops cookies left by an earlier attempt`() = runBlocking<Unit> {
        val server = FakeNeteaseServer(
            "/weapi/w/login/cellphone" to Reply("""{"code":502,"message":"密码错误"}""")
        )
        val transport = NeteaseWebLoginTransport(server.client)
        transport.seedCookieStoreFromSnapshot(mapOf("MUSIC_U" to "stale"))
        val client = NeteasePhoneLoginClient(transport) { NeteaseYdDeviceSnapshot() }

        val result = client.loginWithPassword(NeteasePhoneNumber("86", "13800138000"), "wrong")

        assertEquals(NeteasePhoneLoginResult.Rejected(502, "密码错误"), result)
        assertFalse(transport.currentCookies().containsKey("MUSIC_U"))
    }

    private class Reply(val body: String, val onServe: () -> Unit = {})

    private class FakeNeteaseServer(vararg routes: Pair<String, Reply>) {
        val replies = linkedMapOf(*routes)
        val requests = mutableListOf<Request>()
        val paths: List<String> get() = requests.map { it.url.encodedPath }
        val client: OkHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                requests += request
                val reply = replies[request.url.encodedPath] ?: error("unexpected ${request.url.encodedPath}")
                reply.onServe()
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(reply.body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
    }
}
