package moe.ouom.neriplayer.mod.server

import java.net.ConnectException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.mod.manifest.ModPermission
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 从真正的脚本到真正的端口 */
class ModServersTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val harness by lazy { ModTestHarness(folder.root) }
    private val client = OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS).build()
    private val port = freePort()

    @Before
    fun engine() = HostEngine.require()

    @After
    fun close() = harness.close()

    private suspend fun open(routes: String, options: String = "", vararg tags: String = arrayOf("permission server")) {
        harness.keepServers()
        harness.install(neri("neri.server.listen({ port: $port, $options routes: { $routes } })", *tags))
        opened()
    }

    private suspend fun opened() = withTimeout(10_000) {
        assertNull("port $port", harness.manager.servers.states.first { ID in it }.getValue(ID).problem)
    }
    private suspend fun closed() = withTimeout(10_000) { harness.manager.servers.states.first { ID !in it } }
    private suspend fun key() = checkNotNull(harness.manager.servers.address(ID)).local.substringAfter("key=")

    private suspend fun send(path: String, change: Request.Builder.() -> Unit = {}) = send(path, key(), change)
    private fun send(path: String, key: String?, change: Request.Builder.() -> Unit = {}): Response = client.newCall(
        Request.Builder().url("http://127.0.0.1:$port$path").apply { if (key != null) header("Authorization", "Bearer $key") }.apply(change).build()
    ).execute()

    private suspend fun answer(path: String, change: Request.Builder.() -> Unit = {}) = send(path, change = change).use { "${it.code} ${it.body.string()}" }

    @Test
    fun aRequestReachesItsRoute() = runBlocking {
        open(
            """
            'GET /songs/:id': ({ params, query }) => ({ json: { id: params.id, page: query.page } }),
            'GET /songs/first': () => 'the first',
            'POST /echo': (request) => ({ json: { body: request.json(), type: request.headers['content-type'], method: request.method } }),
            'POST /form': (request) => request.form().name,
            'PUT /raw': (request) => ({ status: 201, bytes: request.bytes(), type: 'image/png', headers: { 'X-Size': request.bytes().length } }),
            'GET /page': () => ({ html: '<h1>你好</h1>' }),
            'GET /text': () => ({ json: 'quoted' }),
            'DELETE /quiet': () => {},
            """
        )
        assertEquals("""200 {"id":"晴 天","page":"2"}""", answer("/songs/%E6%99%B4%20%E5%A4%A9?page=2"))
        assertEquals("200 the first", answer("/songs/first"))
        assertEquals("""200 {"body":[1],"method":"POST"}""", answer("/echo") { post("[1]".toRequestBody()) })
        assertEquals("400 the body is not JSON", answer("/echo") { post("[1".toRequestBody()) })
        assertEquals("200 a b", answer("/form") { post("name=a+b".toRequestBody()) })
        send("/raw") { put(byteArrayOf(-1, 0, 7).toRequestBody(null)) }.use {
            assertEquals(listOf(201, "image/png", "3"), listOf(it.code, it.header("Content-Type"), it.header("X-Size")))
            assertEquals(listOf<Byte>(-1, 0, 7), it.body.bytes().toList())
        }
        send("/page") { head() }.use { assertEquals(listOf("200", "text/html; charset=utf-8", "15"), listOf("${it.code}", it.header("Content-Type"), it.header("Content-Length"))) }
        assertEquals("200 \"quoted\"", answer("/text"))
        assertEquals("204 ", answer("/quiet") { delete() })
        assertEquals("404 there is nothing here", answer("/quiet"))
    }

    /** 整个网站放在包里时，脚本只说在哪个文件夹 */
    @Test
    fun aWebsiteComesStraightFromThePackage() = runBlocking {
        val code = ModPackage.ofScript(neri("neri.server.listen({ port: $port, onRequest: ({ path }) => ({ file: 'www' + (path === '/' ? '/index.html' : path) }) })", "permission server"))
        harness.keepServers()
        harness.install(code.asPackage().with("www/index.html", "<h1>你好</h1>").with("www/app.js", "'use strict'"))
        opened()
        send("/").use { assertEquals("text/html; charset=utf-8" to "<h1>你好</h1>", it.header("Content-Type") to it.body.string()) }
        send("/app.js").use { assertEquals("text/javascript; charset=utf-8", it.header("Content-Type")) }
        assertEquals("404 there is no file 'www/none.css'", answer("/none.css"))
        assertEquals("the rest of the package can be reached only as the script says", 404, send("/%2e%2e/mod.js").use { it.code })
    }

    @Test
    fun aHeadRequestGoesToItsOwnRouteFirst() = runBlocking {
        open("'GET /a': () => ({ html: 'x', headers: { 'X-By': 'get' } }), 'HEAD /a': () => ({ status: 200, headers: { 'X-By': 'head' } }), 'GET /b': () => ({ html: 'x', headers: { 'X-By': 'get' } })")
        assertEquals(listOf("head", "get"), listOf("/a", "/b").map { path -> send(path) { head() }.use { it.header("X-By") } })
    }

    @Test
    fun anAnswerThatIsTooLargeFailsAloneAndTheModKeepsRunning() = runBlocking {
        open(
            """
            'GET /most': () => ({ bytes: new Uint8Array(5 * 1024 * 1024) }),
            'GET /more': () => ({ bytes: new Uint8Array(5 * 1024 * 1024 + 1) }),
            'GET /far': () => 'a'.repeat(9 * 1024 * 1024),
            'POST /ask': async () => { await neri.storage.set('note', 'a'.repeat(9 * 1024 * 1024)) },
            'GET /small': () => 'still here',
            """
        )
        send("/most").use { assertEquals(5L * 1024 * 1024, it.body.bytes().size.toLong()) }
        listOf("/more", "/far").forEach { path -> assertEquals(path, 500, send(path).use { it.code }) }
        assertEquals(500, send("/ask") { post("".toRequestBody()) }.use { it.code })
        val log = harness.log(ID)
        assertTrue(log, "GET /more failed: the answer is larger than 5 MB" in log)
        listOf("GET /far", "POST /ask").forEach { assertTrue(log, "$it failed: this is too much at once, at most 8 MB of JSON" in log) }
        assertEquals("200 still here", answer("/small"))
    }

    @Test
    fun theKeyIsNeededAndTheScriptNeverSeesIt() = runBlocking {
        open("'GET /': ({ headers, query }) => ({ json: { headers: Object.keys(headers), query } })")
        assertEquals(401, send("/", key = null).use { it.code })
        assertEquals(401, send("/", key = "wrong").use { it.code })
        assertEquals(403, send("/") { header("Host", "evil.example") }.use { it.code })
        assertEquals(403, send("/") { header("Origin", "https://evil.example") }.use { it.code })
        val page = send("/?key=${key()}&a=1", key = null) { header("Accept", "text/html") }.use {
            val body = it.body.string()
            assertTrue(body, """"query":{"a":"1"}""" in body && "authorization" !in body)
            assertEquals("a cookie would reach other ports too", listOf(null, "same-origin"), listOf(it.header("Set-Cookie"), it.header("Referrer-Policy")))
            it.request.url.toString()
        }
        assertEquals("http://127.0.0.1:$port/~${key()}/?a=1", page)
        send("/", key = null) { header("Referer", page) }.use {
            assertEquals("http://127.0.0.1:$port/~${key()}/", it.request.url.toString())
            assertTrue("referer" !in it.body.string())
        }
        assertFalse(key() in harness.log(ID))
    }

    @Test
    fun aScriptMayPrintItsAddressButTheLogHidesTheKey() = runBlocking {
        open("'GET /': async () => { console.log('open', await neri.server.address()); return neri.server.address().then((it) => ({ json: it })) }")
        val key = key()
        assertEquals("""200 {"port":$port,"open":false,"local":"http://127.0.0.1:$port/?key=$key","lan":null,"problem":null}""", answer("/"))
        val log = harness.log(ID)
        assertTrue(log, "?key=***" in log && key !in log)
    }

    @Test
    fun aFailureIsExplainedInTheLogOnly() = runBlocking {
        open("'GET /': () => { throw new Error('secret detail') }, 'GET /song': () => ({ title: '晴天' }), 'GET /teapot': () => { throw Object.assign(new Error('short and stout'), { status: 418 }) }")
        assertEquals("500 the mod could not answer, its log in NeriPlayer says why", answer("/"))
        assertTrue(harness.log(ID), "GET / failed: secret detail\n    at mod.js:" in harness.log(ID))
        assertEquals(500, send("/song").use { it.code })
        assertTrue(harness.log(ID), "a route returns text" in harness.log(ID))
        assertEquals("418 short and stout", answer("/teapot"))
    }

    @Test
    fun withoutThePermissionNothingOpens() = runBlocking {
        harness.keepServers()
        val script = neri("neri.server.listen({ port: $port, onRequest: () => 'hi' })\nneri.server.address().catch((error) => console.log(error.message))", "permission server")
        harness.install(script, grants = emptySet())
        harness.waitFor("the refusal") { "permission server is not granted" in harness.log(ID) }
        assertThrows(ConnectException::class.java) { send("/", key = null) }
        harness.manager.setGranted(ID, ModPermission.Server, true)
        opened()
        assertEquals("200 hi", answer("/anything"))
    }

    @Test
    fun turningItOffClosesThePortAndUninstallingForgetsTheKey() = runBlocking {
        open("'GET /': () => 'hi'")
        val key = key()
        harness.manager.setGranted(ID, ModPermission.Server, false)
        closed()
        assertThrows(ConnectException::class.java) { send("/", key) }
        harness.manager.setGranted(ID, ModPermission.Server, true)
        opened()
        assertEquals("the address stays the same", key, key())
        harness.manager.setEnabled(ID, false)
        closed()
        assertThrows(ConnectException::class.java) { send("/", key) }
        harness.manager.setEnabled(ID, true)
        opened()
        harness.manager.uninstall(ID)
        closed()
        assertNull(harness.vault.sessions["$ID/server"])
    }

    @Test
    fun theNextStartOpensThePortWithoutRunningTheScript() = runBlocking {
        open("'GET /': () => 'awake'")
        val key = key()
        harness.manager.setGranted(ID, ModPermission.Server, false)
        closed()
        // 写盘在后台进行，下次打开之前要先等它写完
        harness.waitFor("the port on disk") { "$port" in folder.root.resolve("index.json").readText() }
        ModTestHarness(folder.root).use { next ->
            next.vault.sessions += harness.vault.sessions
            next.keepServers()
            next.manager.setGranted(ID, ModPermission.Server, true)
            withTimeout(10_000) { next.manager.servers.states.first { ID in it } }
            assertEquals("nobody asked for anything yet", 0, next.connector.connections.get())
            assertEquals("awake", send("/", key).use { it.body.string() })
            assertEquals(1, next.connector.connections.get())
        }
    }

    @Test
    fun aNewKeyEndsTheOldOne() = runBlocking {
        open("'GET /': () => 'hi', 'GET /events': () => ({ stream: 'news', data: { first: true } }), 'POST /push': async () => String(await neri.server.push('news', { n: 1 }))")
        val old = key()
        send("/events").use { stream ->
            assertEquals("text/event-stream; charset=utf-8", stream.header("Content-Type"))
            assertEquals("""data: {"first":true}""", stream.body.source().readUtf8Line())
            assertEquals("200 1", answer("/push") { post("".toRequestBody()) })
            stream.body.source().readUtf8Line()
            assertEquals("""data: {"n":1}""", stream.body.source().readUtf8Line())
            harness.manager.servers.renewKey(ID)
            stream.body.source().readUtf8Line()
            assertNull("the listener with the old key is gone", stream.body.source().readUtf8Line())
        }
        assertEquals(401, send("/", old).use { it.code })
        assertEquals("200 hi", answer("/"))
    }

    @Test
    fun anAllowedWebsiteMayAskWithTheKey() = runBlocking {
        open("'GET /': () => 'hi'", "origins: 'https://Example.com', ")
        val site = "https://example.com"
        send("/", key = null) { method("OPTIONS", null).header("Origin", site).header("Access-Control-Request-Method", "GET") }.use {
            assertEquals(listOf("204", site), listOf("${it.code}", it.header("Access-Control-Allow-Origin")))
        }
        send("/") { header("Origin", site) }.use { assertEquals(listOf("200", site), listOf("${it.code}", it.header("Access-Control-Allow-Origin"))) }
        send("/").use { assertNull(it.header("Access-Control-Allow-Origin")) }
        assertEquals(403, send("/", key = null) { method("OPTIONS", null).header("Origin", "https://evil.example").header("Access-Control-Request-Method", "GET") }.use { it.code })
    }

    @Test
    fun aWrongDeclarationIsExplained() = runBlocking {
        harness.keepServers()
        for ((code, message) in listOf(
            "{ port: 80, onRequest: () => 1 }" to "port must be a whole number from 1024 to 65535",
            "{ port: 8790 }" to "listen needs routes or onRequest",
            "{ port: 8790, routes: { '/now': () => 1 } }" to "routes look like 'GET /now' or 'POST /songs/:id': /now",
            "{ port: 8790, onRequest: () => 1, origins: ['*'] }" to "origins look like 'https://example.com': *",
        )) {
            val mod = harness.install(neri("neri.server.listen($code)", "permission server"))
            assertTrue(mod.haltMessage, message in mod.haltMessage)
        }
        harness.install(neri("neri.server.listen({ port: $port, onRequest: () => 'hi' })\nneri.server.stop()\nneri.server.address().then((it) => console.log('address', it))", "permission server"))
        harness.waitFor("no address") { "address null" in harness.log(ID) }
        assertNull(harness.manager.find(ID)?.contributions?.server)
    }
}
