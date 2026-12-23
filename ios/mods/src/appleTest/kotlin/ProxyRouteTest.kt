@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package okhttp3

import java.io.IOException
import java.net.ConnectException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import moe.ouom.neriplayer.engine.network.RoutedSession
import moe.ouom.neriplayer.engine.network.SessionRoute
import moe.ouom.neriplayer.mod.broker.LocalConnections
import moe.ouom.neriplayer.mod.broker.ModDeniedException
import moe.ouom.neriplayer.mod.broker.ModHttp
import moe.ouom.neriplayer.mod.broker.NetworkScope
import moe.ouom.neriplayer.mod.manifest.NetworkRule
import okhttp3.route.neri_route_proxy
import okhttp3.route.neri_route_reset
import okhttp3.route.neri_route_resolver
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration

/** 应用里设的代理和加密解析对模组的连接同样有效。代理和解析服务都是本机上假的，什么也不会发出去 */
class ProxyRouteTest {
    private val proxy = MockWebServer()
    private val connections = ArrayList<Connection?>()
    private val client = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).addNetworkInterceptor { chain ->
        connections += chain.connection()
        chain.proceed(chain.request())
    }.build()

    @BeforeTest
    fun start() = proxy.start()

    @AfterTest
    fun restore() {
        neri_route_reset()
        SessionRoute.bypassesSystemProxy = false
        proxy.close()
    }

    /** 与应用里的 NetworkRoute 一样，本机和局域网不经过代理 */
    private fun useProxy() {
        neri_route_proxy(proxy.port.toString())
        SessionRoute.bypassesSystemProxy = false
    }

    private fun tunnel(body: String) {
        proxy.enqueue(MockResponse())
        proxy.enqueue(MockResponse(body = body))
    }

    private fun get(url: String, client: OkHttpClient = this.client): String =
        client.newCall(Request.Builder().url(url).build()).execute().use { it.body.string() }

    /** 开着的连接换了代理也不会断，只能换一个会话 */
    @Test
    fun aChangedRouteGetsAFreshSession() {
        val session = RoutedSession { NSURLSession.sessionWithConfiguration(NSURLSessionConfiguration.ephemeralSessionConfiguration) }
        val before = session.current()
        assertEquals(before, session.current())
        SessionRoute.bypassesSystemProxy = false
        assertNotEquals(before, session.current())
    }

    @Test
    fun requestsGoThroughTheProxyOfTheApp() {
        useProxy()
        tunnel("through the proxy")
        assertEquals("through the proxy", get("http://music.example/song"))
        assertEquals("CONNECT", proxy.takeRequest().method)
        assertEquals("/song", proxy.takeRequest().url.encodedPath)
        assertEquals(Proxy.Type.HTTP, connections.single()!!.route().proxy.type())
    }

    /** 走代理时看不到真正的地址，写明了局域网的照样拦，公网的不能因为代理就在本机而被误拦 */
    @Test
    fun modsAreStillKeptOutOfTheLocalNetwork() = runBlocking {
        useProxy()
        val http = ModHttp(OkHttpClient(), LocalConnections { false })
        val scope = NetworkScope(listOf(requireNotNull(NetworkRule.parse("*"))), localAllowed = false)
        tunnel("fine")
        assertEquals("fine", http.fetch(scope, address("http://music.example/")).jsonObject["body"]!!.jsonPrimitive.content)
        assertFailsWith<ModDeniedException> { http.fetch(scope, address("http://192.168.1.1/")) }
        assertFailsWith<ModDeniedException> { http.fetch(scope, address("http://localhost:${proxy.port}/")) }
        assertEquals(2, proxy.requestCount)
    }

    private fun address(url: String): JsonElement = buildJsonObject { put("url", url) }

    @Test
    fun aConnectionMadeBeforeTheProxyIsNotUsedAfterwards() {
        val home = MockWebServer().apply { start() }
        try {
            home.enqueue(MockResponse(body = "one"))
            home.enqueue(MockResponse(body = "two"))
            repeat(2) { get(home.url("/").toString()) }
            assertEquals(1, connections.toSet().size)
            home.enqueue(MockResponse(body = "three"))
            useProxy()
            // 本机不经过代理，这里只看连接有没有换新的
            get(home.url("/").toString())
            assertEquals(2, connections.toSet().size)
            assertEquals(Proxy.Type.DIRECT, connections.last()!!.route().proxy.type())
            assertEquals(0, proxy.requestCount)
        } finally {
            home.close()
        }
    }

    /** 这个地址直接连不上，系统会改走代理。写明不走代理的宁可失败，请求也不能从那里出去 */
    @Test
    fun aDirectClientNeverUsesTheProxy() {
        useProxy()
        val url = "http://255.255.255.255/"
        proxy.enqueue(MockResponse())
        assertFailsWith<ConnectException> { get(url, client.newBuilder().proxy(Proxy.NO_PROXY).build()) }
        assertEquals(listOf("CONNECT"), List(proxy.requestCount) { proxy.takeRequest().method })
        assertTrue(connections.isEmpty())
        tunnel("proxied")
        assertEquals("proxied", get(url))
    }

    /** 名字只问加密的解析服务。它在这里答不上来，看得到有人来问过就够了 */
    @Test
    fun namesAreAskedFromTheEncryptedResolver() {
        neri_route_resolver("https://resolver.example:${proxy.port}/dns-query", proxy.port.toString())
        val quick = client.newBuilder().connectTimeout(4, TimeUnit.SECONDS).build()
        assertFailsWith<IOException> { get("http://music.example/", quick) }
        assertTrue(proxy.greetings > 0, "nobody asked the resolver")
        assertTrue(connections.isEmpty())
    }
}
