package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.NetworkRule
import moe.ouom.neriplayer.mod.runtime.ModTimeoutException
import moe.ouom.neriplayer.mod.text
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ModNetworkTest {
    private val server = MockWebServer()
    private val leakyCookies = object : CookieJar {
        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            listOf(Cookie.Builder().name("session").value("app-secret").domain(url.host).build())

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
    }
    private val http = ModHttp(
        OkHttpClient.Builder()
            .cookieJar(leakyCookies)
            .addInterceptor { it.proceed(it.request().newBuilder().header("Authorization", "app-secret").build()) }
            .dns { host -> if (host == "rebind.example.com") listOf(InetAddress.getByName("127.0.0.1")) else Dns.SYSTEM.lookup(host) }
            .build(),
        LocalConnections { false }
    )

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() = server.close()

    private fun scope(vararg hosts: String, local: Boolean = true) =
        NetworkScope(hosts.map { checkNotNull(NetworkRule.parse(it)) }, local)

    private fun fetch(scope: NetworkScope, url: String, build: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}): JsonObject =
        runBlocking { http.fetch(scope, buildJsonObject { put("url", url); build() }).jsonObject }

    @Test
    fun appCredentialsNeverLeaveWithAModRequest() {
        server.enqueue(MockResponse.Builder().body("ok").addHeader("X-Test", "1").build())
        val response = fetch(scope("localhost"), "http://localhost:${server.port}/a")
        val request = server.takeRequest()
        assertNull(request.headers["Cookie"])
        assertNull(request.headers["Authorization"])
        assertEquals("ok", response["body"].text())
        assertEquals("1", response["headers"]?.jsonObject?.get("x-test").text())
    }

    @Test
    fun hostOutsideTheListIsDenied() {
        val error = assertThrows(ModDeniedException::class.java) { fetch(scope("api.example.com"), "http://localhost:${server.port}/") }
        assertEquals(ModPermission.Network, error.permission)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun localAddressesNeedTheirOwnPermission() {
        for (host in listOf("localhost", "127.0.0.1", "[::1]", "0.0.0.0", "127.1")) {
            val error = assertThrows(host, ModDeniedException::class.java) {
                fetch(scope("*", local = false), "http://$host:${server.port}/")
            }
            assertEquals(ModPermission.LocalNetwork, error.permission)
        }
        assertEquals(0, server.requestCount)
    }

    /** 播放器靠它分得出该马上再试还是别再等 */
    @Test
    fun aBrokenConnectionAndASlowServerAreToldApart() {
        assertEquals("network", networkCodeOf(UnknownHostException("a")))
        assertEquals("network", networkCodeOf(IOException("wrapped", ConnectException("refused"))))
        assertEquals("network", networkCodeOf(SSLHandshakeException("bad")))
        assertEquals("timeout", networkCodeOf(SocketTimeoutException()))
        assertEquals("timeout", networkCodeOf(IOException("wrapped", ModTimeoutException("slow"))))
        assertNull(networkCodeOf(IOException("too many redirects")))
        assertNull(networkCodeOf(ModDeniedException(ModPermission.Network, "not in the list")))
    }

    @Test
    fun publicNameResolvingToThisDeviceIsBlockedBeforeSending() {
        val error = assertThrows(ModDeniedException::class.java) {
            fetch(scope("*", local = false), "http://rebind.example.com:${server.port}/")
        }
        assertEquals(ModPermission.LocalNetwork, error.permission)
        assertEquals(0, server.requestCount)
    }

    /** 开着 VPN 时，代理软件给域名分配的虚拟地址可能落在任何私有网段，证书已经证明对方身份时不能误拦 */
    @Test
    fun verifiedCertificateCountsOnlyWhileAVpnMayHandOutFakeAddresses() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("rebind.example.com").build()
        val serverSide = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val trusting = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val client = OkHttpClient.Builder().dns { listOf(InetAddress.getByName("127.0.0.1")) }
        MockWebServer().use { secure ->
            secure.useHttps(serverSide.sslSocketFactory())
            secure.start()
            secure.enqueue(MockResponse.Builder().body("ok").build())
            val message = buildJsonObject { put("url", "https://rebind.example.com:${secure.port}/") }
            val unknownIssuer = ModHttp(client.build(), LocalConnections { true })
            assertThrows(SSLHandshakeException::class.java) {
                runBlocking { unknownIssuer.fetch(scope("*", local = false), message) }
            }
            val trusted = client.sslSocketFactory(trusting.sslSocketFactory(), trusting.trustManager).build()
            val verified = ModHttp(trusted, LocalConnections { true })
            val response = runBlocking { verified.fetch(scope("*", local = false), message).jsonObject }
            assertEquals("ok", response["body"].text())
            // 家里的设备也可以有合法证书
            val error = assertThrows(ModDeniedException::class.java) {
                runBlocking { ModHttp(trusted, LocalConnections { false }).fetch(scope("*", local = false), message) }
            }
            assertEquals(ModPermission.LocalNetwork, error.permission)
            assertEquals("nothing was sent to it", 1, secure.requestCount)
        }
    }

    @Test
    fun encryptedFormIsNeverResentInTheClear() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverSide = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val trusting = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val client = OkHttpClient.Builder().sslSocketFactory(trusting.sslSocketFactory(), trusting.trustManager).build()
        MockWebServer().use { secure ->
            secure.useHttps(serverSide.sslSocketFactory())
            secure.start()
            val plain = "http://localhost:${server.port}/login"
            fun send(code: Int) = runBlocking {
                secure.enqueue(MockResponse.Builder().code(code).addHeader("Location", plain).build())
                ModHttp(client, LocalConnections { false }).fetch(scope("*"), buildJsonObject {
                    put("url", "https://localhost:${secure.port}/login"); put("method", "POST"); put("body", "password=1")
                })
            }
            for (code in listOf(307, 308)) assertThrows(java.io.IOException::class.java) { send(code) }
            assertEquals(0, server.requestCount)
            server.enqueue(MockResponse.Builder().body("moved").build())
            assertEquals("moved", send(302).jsonObject["body"].text())
            assertEquals("GET" to 0, server.takeRequest().let { it.method to (it.body?.size ?: 0) })
        }
    }

    @Test
    fun redirectCannotEscapeTheAllowList() {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://127.0.0.1:${server.port}/inside").build())
        assertThrows(ModDeniedException::class.java) { fetch(scope("localhost"), "http://localhost:${server.port}/") }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun redirectToAnotherHostDropsCredentials() {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://127.0.0.1:${server.port}/b").build())
        server.enqueue(MockResponse.Builder().body("done").build())
        val response = fetch(scope("*"), "http://localhost:${server.port}/a") {
            putJsonObject("headers") { put("Authorization", "mine") }
        }
        assertEquals("mine", server.takeRequest().headers["Authorization"])
        assertNull(server.takeRequest().headers["Authorization"])
        assertEquals("done", response["body"].text())
    }

    @Test
    fun bodiesAreSentAsDeclared() {
        repeat(2) { server.enqueue(MockResponse.Builder().body("").build()) }
        fetch(scope("*"), "http://localhost:${server.port}/") {
            put("method", "POST")
            put("body", "a=1")
            putJsonObject("headers") { put("content-type", "application/x-www-form-urlencoded") }
        }
        val form = server.takeRequest()
        assertEquals("a=1", form.body?.utf8())
        assertEquals("application/x-www-form-urlencoded", form.headers["Content-Type"])
        fetch(scope("*"), "http://localhost:${server.port}/") {
            put("method", "POST")
            putJsonArray("multipart") { add(buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("k")); add(kotlinx.serialization.json.JsonPrimitive("v")) }) }
        }
        assertTrue(server.takeRequest().headers["Content-Type"].orEmpty().startsWith("multipart/form-data; boundary="))
    }

    @Test
    fun rawBytesAreSentAndOversizedBodiesAreRefused() {
        repeat(2) { server.enqueue(MockResponse.Builder().body("").build()) }
        fetch(scope("*"), "http://localhost:${server.port}/") { put("method", "PUT"); put("bodyBase64", "AAEC") }
        assertEquals("000102", server.takeRequest().body?.hex())
        fetch(scope("*"), "http://localhost:${server.port}/") { put("method", "POST") }
        assertEquals(0, server.takeRequest().body?.size)
        val error = assertThrows(java.io.IOException::class.java) {
            fetch(scope("*"), "http://localhost:${server.port}/") { put("method", "POST"); put("body", "a".repeat(2 * 1024 * 1024 + 1)) }
        }
        assertEquals("request body is too large", error.message)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun responsesAreDecodedAsDeclared() {
        val chinese = okio.Buffer().writeString("你好", java.nio.charset.Charset.forName("GBK"))
        server.enqueue(MockResponse.Builder().body(chinese).addHeader("Content-Type", "text/plain; charset=GBK").build())
        assertEquals("你好", fetch(scope("*"), "http://localhost:${server.port}/")["body"].text())
        server.enqueue(MockResponse.Builder().body(okio.Buffer().write(byteArrayOf(0, 1, 2))).build())
        val binary = fetch(scope("*"), "http://localhost:${server.port}/") { put("binary", true) }
        assertEquals("AAEC", binary["bodyBase64"].text())
        server.enqueue(MockResponse.Builder().body("a".repeat(8 * 1024 * 1024 + 1)).build())
        val error = assertThrows(java.io.IOException::class.java) { fetch(scope("*"), "http://localhost:${server.port}/") }
        assertEquals("response body is too large", error.message)
    }

    @Test
    fun textThatIsReallyBinaryKeepsItsBytes() {
        server.enqueue(MockResponse.Builder().body(okio.Buffer().write(byteArrayOf(-1, 0, 1))).build())
        assertEquals("/wAB", fetch(scope("*"), "http://localhost:${server.port}/")["bodyBase64"].text())
        server.enqueue(MockResponse.Builder().body("你好").build())
        assertNull(fetch(scope("*"), "http://localhost:${server.port}/")["bodyBase64"].text())
    }

    /** 有的接口直接跳到歌曲文件。脚本只要地址，几十兆的内容不该下载 */
    @Test
    fun redirectToASongReportsItsAddressWithoutDownloading() {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/song.flac").build())
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "audio/flac").body("a".repeat(9 * 1024 * 1024)).build())
        val response = fetch(scope("*"), "http://localhost:${server.port}/url")
        val address = "http://localhost:${server.port}/song.flac"
        assertEquals("", response["body"].text())
        assertEquals(listOf(address, address), listOf(response["url"], response["headers"]?.jsonObject?.get("location")).map { it.text() })
        server.enqueue(MockResponse.Builder().body("plain").build())
        assertNull(fetch(scope("*"), "http://localhost:${server.port}/")["headers"]?.jsonObject?.get("location").text())
    }

    /** 一个音源的请求几乎都发给同一台服务器，几个没有回音的不能把后面的堵住 */
    @Test
    fun silentRequestsDoNotBlockOthersToTheSameServer() = runBlocking {
        val waiting = java.util.concurrent.CountDownLatch(8)
        server.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse =
                if (request.url.encodedPath == "/slow") {
                    waiting.countDown()
                    MockResponse.Builder().headersDelay(20, java.util.concurrent.TimeUnit.SECONDS).build()
                } else MockResponse.Builder().body("ok").build()
        }
        val base = "http://localhost:${server.port}"
        val slow = List(8) { launch(kotlinx.coroutines.Dispatchers.IO) { http.fetch(scope("*"), buildJsonObject { put("url", "$base/slow") }) } }
        assertTrue(waiting.await(10, java.util.concurrent.TimeUnit.SECONDS))
        val answer = kotlinx.coroutines.withTimeout(5_000) { http.fetch(scope("*"), buildJsonObject { put("url", "$base/fast") }) }
        assertEquals("ok", answer.jsonObject["body"].text())
        slow.forEach { it.cancel() }
    }

    @Test
    fun redirectsKeepOrDropTheBodyLikeABrowser() {
        fun follow(code: Int, method: String): Pair<String, String?> {
            server.enqueue(MockResponse.Builder().code(code).addHeader("Location", "/next").build())
            server.enqueue(MockResponse.Builder().build())
            fetch(scope("*"), "http://localhost:${server.port}/") {
                put("method", method)
                put("body", "a=1")
                putJsonObject("headers") { put("Authorization", "mine") }
            }
            server.takeRequest()
            val second = server.takeRequest()
            assertEquals("/next", second.url.encodedPath)
            assertEquals("mine", second.headers["Authorization"])
            return second.method to second.body?.utf8()?.ifEmpty { null }
        }
        assertEquals("GET" to null, follow(302, "POST"))
        assertEquals("POST" to "a=1", follow(307, "POST"))
        assertEquals("HEAD" to null, follow(301, "HEAD"))
    }

    @Test
    fun aRedirectCanBeReadInsteadOfFollowed() {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "https://elsewhere.example.org/a").build())
        val response = fetch(scope("localhost"), "http://localhost:${server.port}/") { put("redirect", "manual") }
        assertEquals("302", response["status"].text())
        assertEquals("https://elsewhere.example.org/a", response["headers"]?.jsonObject?.get("location").text())
    }

    @Test
    fun redirectWithoutATargetIsAnOrdinaryAnswerAndLoopsEnd() {
        server.enqueue(MockResponse.Builder().code(302).build())
        assertEquals("302", fetch(scope("*"), "http://localhost:${server.port}/")["status"].text())
        repeat(6) { server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/again").build()) }
        val error = assertThrows(java.io.IOException::class.java) { fetch(scope("*"), "http://localhost:${server.port}/") }
        assertEquals("too many redirects", error.message)
    }

    @Test
    fun addressesWrittenInUnusualWaysAreStillLocal() {
        for (host in listOf("LOCALHOST", "a.localhost", "nas.local", "nas.local.", "[::1]", "::zz", "10.1.2.3")) {
            assertTrue(host, LocalAddress.isLocalLiteral(host))
        }
        for (host in listOf("example.com", "localhost.example.com", "8.8.8.8")) assertFalse(host, LocalAddress.isLocalLiteral(host))
        val mapped = { last: Int -> ByteArray(16).also { it[10] = -1; it[11] = -1; it[12] = if (last == 1) 10 else 8; it[15] = 1 } }
        assertTrue(LocalAddress.isLocal(java.net.Inet6Address.getByAddress(null, mapped(1), 0)))
        assertFalse(LocalAddress.isLocal(java.net.Inet6Address.getByAddress(null, mapped(2), 0)))
        for (address in listOf("100.63.0.1", "100.128.0.1", "2001:4860:4860::8888")) {
            assertFalse(address, LocalAddress.isLocal(InetAddress.getByName(address)))
        }
    }

    @Test
    fun fakeIpRangeIsNotTreatedAsLocal() {
        for (address in listOf("198.18.0.12", "fc00::12")) assertFalse(address, LocalAddress.isLocal(InetAddress.getByName(address)))
        for (address in listOf("10.0.0.1", "172.16.3.4", "192.168.1.1", "169.254.1.1", "100.100.1.1", "fd00::1", "fe80::1", "::ffff:192.168.1.1")) {
            assertTrue(address, LocalAddress.isLocal(InetAddress.getByName(address)))
        }
    }
}
