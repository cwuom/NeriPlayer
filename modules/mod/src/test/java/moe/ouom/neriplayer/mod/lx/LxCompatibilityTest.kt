package moe.ouom.neriplayer.mod.lx

import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.text
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 用公开文档里的写法验证洛雪自定义源协议，不包含任何真实音源脚本 */
class LxCompatibilityTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private fun script(body: String) = """
        /*!
         * @name 测试音乐源
         * @description 我只是一个测试音乐源哦
         * @version 1.0.0
         * @author xxx
         * @homepage http://xxx
         */
    """.trimIndent() + "\n" + body

    private suspend fun ask(modId: String, action: String = "musicUrl", songmid: String = "42"): JsonElement =
        harness.manager.call(modId, "lx.request", buildJsonObject {
            put("source", "wy")
            put("action", action)
            putJsonObject("info") {
                put("type", "320k")
                putJsonObject("musicInfo") { put("songmid", songmid) }
            }
        }, ModPermission.Source)

    /** 面向旧安卓打包的脚本：垫片在前、说明在后，代码是转译过的 ES5 */
    @Test
    fun scriptBundledForOldWebViewsRuns() = runBlocking {
        val mod = harness.install("""
            /* ===== shim ===== */
            if (typeof globalThis === 'undefined') { window.globalThis = window; }
            (function () {
              if (!Array.prototype.includes) { Array.prototype.includes = function () { return false } }
              if (!Object.assign) { Object.assign = function (target) { return target } }
            })();
            /*
             * @name 打包过的源
             * @version 1.1.0
             */
            var host = globalThis.lx, EVENT_NAMES = host.EVENT_NAMES, on = host.on, send = host.send;
            function encode(text) { return host.utils.buffer.bufToString(host.utils.buffer.from(text, 'utf-8'), 'base64'); }
            on(EVENT_NAMES.request, function (payload) {
              if (payload.action !== 'musicUrl') return Promise.reject(new Error('action not support'));
              return new Promise(function (resolve) {
                var slow = setTimeout(function () { resolve('http://slow.example.com/a.mp3'); }, 60000);
                setTimeout(function () {
                  clearTimeout(slow);
                  resolve('http://cdn.example.com/' + encode(payload.info.musicInfo.songmid) + '.mp3');
                }, 5);
              });
            });
            send(EVENT_NAMES.inited, { openDevTools: false, sources: {
              wy: { name: 'wy', type: 'music', actions: ['musicUrl'], qualitys: ['128k', '320k', 'flac', 'hires', 'master'] },
            } });
        """.trimIndent())
        assertEquals("打包过的源", mod.manifest.name)
        assertEquals(listOf("128k", "320k", "flac"), mod.contributions.lxSources["wy"]?.qualities)
        assertEquals("\"http://cdn.example.com/NDI=.mp3\"", ask(mod.id).toString())
    }

    @Test
    fun documentedTemplateWorksEndToEnd() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("""{"url":"https://cdn.example.com/a.mp3"}""").build())
            val mod = harness.install(script("""
                const { EVENT_NAMES, request, on, send } = globalThis.lx
                const qualitys = { wy: { '128k': '128', '320k': '320' } }
                const httpRequest = (url, options) => new Promise((resolve, reject) => {
                  request(url, options, (err, resp) => { if (err) return reject(err); resolve(resp.body) })
                })
                const apis = { wy: { musicUrl({ songmid }, quality) {
                  return httpRequest('${server.url("/url")}?id=' + songmid + '&q=' + quality, { method: 'GET', headers: { 'X-Key': 'k' } })
                    .then((data) => data.url)
                } } }
                on(EVENT_NAMES.request, ({ source, action, info }) =>
                  apis[source][action](info.musicInfo, qualitys[source][info.type]))
                send(EVENT_NAMES.inited, { openDevTools: false, sources: {
                  wy: { name: '网易', type: 'music', actions: ['musicUrl'], qualitys: ['128k', '320k', 'hires'] },
                  zz: { name: 'unknown', type: 'music', actions: ['musicUrl'], qualitys: ['128k'] },
                } })
            """))
            assertEquals(ModKind.Lx, mod.manifest.kind)
            assertEquals(setOf("wy"), mod.contributions.lxSources.keys)
            assertEquals(listOf("128k", "320k"), mod.contributions.lxSources["wy"]?.qualities)
            // 测试服务器在本机，脚本源默认不能碰局域网
            val denied = runCatching { ask(mod.id) }
            assertTrue("local network" in denied.exceptionOrNull()?.message.orEmpty())
        }
    }

    @Test
    fun responseShapeMatchesTheProtocol() = runBlocking {
        val mod = harness.install(script("""
            const { on, send, EVENT_NAMES, utils, currentScriptInfo, version, env } = lx
            on(EVENT_NAMES.request, async ({ action }) => action === 'lyric'
              ? { lyric: '[00:00.00]a', tlyric: 1 }
              : 'https://example.com/' + [version, env, currentScriptInfo.name, currentScriptInfo.rawScript.length > 100].join('/'))
            send(EVENT_NAMES.inited, { sources: { wy: { type: 'music', actions: ['musicUrl'], qualitys: ['320k'] } } })
        """))
        assertEquals("https://example.com/2.0.0/mobile/测试音乐源/true", ask(mod.id).text())
        val lyric = ask(mod.id, "lyric").jsonObject
        assertEquals("[00:00.00]a", lyric["lyric"].text())
        assertEquals("null", lyric["tlyric"].toString())
    }

    @Test
    fun utilitiesMatchNodeResults() = runBlocking {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair()
        val key = pair.public as RSAPublicKey
        val pem = "-----BEGIN PUBLIC KEY-----\\n" + Base64.getEncoder().encodeToString(key.encoded) + "\\n-----END PUBLIC KEY-----"
        val mod = harness.install(script("""
            const { utils, on, send, EVENT_NAMES } = lx
            const { buffer, crypto } = utils
            const out = {
              md5: crypto.md5('你好'),
              base64: buffer.bufToString(buffer.from('你好 😀'), 'base64'),
              hex: buffer.bufToString(buffer.from('616263', 'hex')),
              cbc: crypto.aesEncrypt('hello', 'aes-128-cbc', '0123456789abcdef', '0123456789abcdef').toString('hex'),
              ecb: buffer.bufToString(crypto.aesEncrypt(buffer.from('hello'), 'aes-128-ecb', '0123456789abcdef', ''), 'base64'),
              rsa: buffer.bufToString(crypto.rsaEncrypt(buffer.from('abc'), '$pem'), 'hex'),
              random: crypto.randomBytes(16).length,
              native: lx.request.toString().includes('[native code]'),
              frozen: Object.isFrozen(lx.utils.crypto),
            }
            on(EVENT_NAMES.request, async () => {
              const packed = await utils.zlib.deflate(buffer.from('zip'))
              out.zlib = buffer.bufToString(await utils.zlib.inflate(packed), 'utf-8')
              return 'https://example.com/' + JSON.stringify(out)
            })
            send(EVENT_NAMES.inited, { sources: { wy: { type: 'music', actions: ['musicUrl'], qualitys: ['320k'] } } })
        """))
        val out = kotlinx.serialization.json.Json.parseToJsonElement(ask(mod.id).text()!!.removePrefix("https://example.com/")).jsonObject
        assertEquals("7eca689f0d3389d9dea66ae112e5cfd7", out["md5"].text())
        assertEquals("5L2g5aW9IPCfmIA=", out["base64"].text())
        assertEquals("abc", out["hex"].text())
        assertEquals(aes("AES/CBC/PKCS5Padding", iv = true).joinToString("") { "%02x".format(it) }, out["cbc"].text())
        assertEquals(Base64.getEncoder().encodeToString(aes("AES/ECB/PKCS5Padding", iv = false)), out["ecb"].text())
        val expected = BigInteger(1, "abc".toByteArray()).modPow(key.publicExponent, key.modulus)
        assertEquals(expected, BigInteger(out["rsa"].text(), 16))
        assertEquals(256, out["rsa"].text()?.length)
        assertEquals("16", out["random"].text())
        assertEquals("true", out["native"].text())
        assertEquals("true", out["frozen"].text())
        assertEquals("zip", out["zlib"].text())
    }

    /** 开着 VPN 时，有证书的域名才算公网，所以用一张自签证书扮演公网服务器 */
    private fun publicServer(run: suspend (MockWebServer) -> Unit) {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("api.example.com").build()
        val serverSide = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val trusting = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val client = OkHttpClient.Builder().dns { listOf(InetAddress.getByName("127.0.0.1")) }
            .sslSocketFactory(trusting.sslSocketFactory(), trusting.trustManager).build()
        harness.close()
        harness = ModTestHarness(folder.newFolder(), httpClient = client, tunnelled = true)
        MockWebServer().use { server ->
            server.useHttps(serverSide.sslSocketFactory())
            server.protocols = listOf(Protocol.HTTP_1_1)
            server.start()
            runBlocking { run(server) }
        }
    }

    @Test
    fun requestsAndResponsesLookLikeOnTheDesktop() = publicServer { server ->
        val base = "https://api.example.com:${server.port}"
        server.enqueue(MockResponse.Builder().body("""{"code":0}""").addHeader("X-Test", "1").build())
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/a.mp3").build())
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "audio/mpeg").body("ID3").build())
        server.enqueue(MockResponse.Builder().body(okio.Buffer().write(byteArrayOf(-1, 2))).build())
        val mod = harness.install(script("""
            const ask = (url, options) => new Promise((resolve, reject) =>
              lx.request(url, options, (error, response, body) => (error ? reject(error) : resolve({ response, body }))))
            lx.on('request', async () => {
              const json = await ask('$base/json', { method: 'post', form: { a: 1, b: '中' }, headers: { 'X-Empty': null, 'X-Number': 7 } })
              const moved = await ask('$base/move')
              const raw = await ask('$base/raw')
              const { response } = json
              return 'https://example.com/' + [
                response.statusCode, response.statusMessage, response.headers['x-test'], json.body.code, response.body === json.body,
                response.bytes, response.raw.toString(), moved.response.headers.location, moved.body === '',
                raw.response.raw.toString('hex'), raw.response.bytes,
              ].join('|')
            })
            lx.send('inited', { sources: { wy: { type: 'music', actions: ['musicUrl'], qualitys: ['320k'] } } })
        """))
        assertEquals("https://example.com/200|OK|1|0|true|10|{\"code\":0}|$base/a.mp3|true|ff02|2", ask(mod.id).text())
        val sent = server.takeRequest()
        assertEquals("POST", sent.method)
        assertEquals("a=1&b=%E4%B8%AD", sent.body?.utf8())
        assertEquals("7", sent.headers["X-Number"])
        assertNull(sent.headers["X-Empty"])
    }

    /** 桌面版的脚本跑在浏览器环境里，常用的几个全局对象要能用，也不能让脚本误以为自己在网页里 */
    @Test
    fun webGlobalsUsedByDesktopScriptsAreAvailable() = runBlocking {
        val mod = harness.install(script("""
            const url = new URL('../b c?x=1&y=%20#top', 'https://User:pw@API.example.com:443/v1/a/index')
            url.searchParams.set('x', '中 文')
            url.searchParams.append('z', "a'b")
            const params = new URLSearchParams({ a: 1, b: 'x y' })
            const relative = new URL('?q=2', 'http://a.com:8080/p/i?x')
            const changed = new URL('https://a.com/?x=1')
            const held = changed.searchParams
            changed.search = '?x=2'
            held.append('y', '3')
            let invalid = 0
            for (const bad of ['a.mp3', 'http://']) try { new URL(bad) } catch (error) { invalid += error instanceof TypeError }
            const out = {
              href: url.href, origin: url.origin, path: url.pathname, y: url.searchParams.get('y'), missing: url.searchParams.get('no'),
              params: params.toString(), pairs: [...params].map((pair) => pair.join(':')).join(), parsed: new URLSearchParams('?k=a+b&k=2').getAll('k'),
              held: held.get('x') + changed.search, relative: relative.href, slashes: new URL('//b.com/x', 'https://a.com').href, invalid, can: URL.canParse('https://a.com'),
              base64: btoa('abc') + atob('YWJj'), bytes: [...new TextEncoder().encode('中')], text: new TextDecoder().decode(new Uint8Array([228, 184, 173])),
              page: typeof window + typeof document, tick: typeof queueMicrotask,
            }
            lx.on('request', async () => 'https://example.com/' + JSON.stringify(out))
            lx.send('inited', { sources: { wy: { type: 'music', actions: ['musicUrl'], qualitys: ['320k'] } } })
        """))
        val out = kotlinx.serialization.json.Json.parseToJsonElement(ask(mod.id).text()!!.removePrefix("https://example.com/")).jsonObject
        val expected = mapOf(
            "href" to "https://User:pw@api.example.com/v1/b%20c?x=%E4%B8%AD+%E6%96%87&y=+&z=a%27b#top",
            "origin" to "https://api.example.com", "path" to "/v1/b%20c", "y" to " ", "missing" to "null",
            "params" to "a=1&b=x+y", "pairs" to "a:1,b:x y", "held" to "2?x=2&y=3", "relative" to "http://a.com:8080/p/i?q=2",
            "slashes" to "https://b.com/x", "invalid" to "2", "can" to "true", "base64" to "YWJjabc", "text" to "中",
            "page" to "undefinedundefined", "tick" to "function"
        )
        assertEquals(expected, expected.mapValues { out[it.key].text() })
        assertEquals("""["a b","2"]""", out["parsed"].toString())
        assertEquals("[228,184,173]", out["bytes"].toString())
    }

    @Test
    fun invalidResultsAndMissingHandlersAreReported() = runBlocking {
        val mod = harness.install(script("""
            lx.on('request', async ({ info }) => info.musicInfo.songmid === '1' ? 'ftp://x' : undefined)
            lx.send('inited', { sources: { wy: { type: 'music', actions: ['musicUrl'], qualitys: ['320k'] } } })
            lx.send('inited', {}).catch((error) => console.log(error.message))
            lx.send('updateAlert', { log: 'new version', updateUrl: 'https://example.com/update' })
        """))
        for (id in listOf("1", "2")) {
            assertTrue("http(s) url" in runCatching { ask(mod.id, songmid = id) }.exceptionOrNull()?.message.orEmpty())
        }
        assertTrue("Script is inited" in harness.log(mod.id))
        harness.waitFor("update notice") { harness.manager.find(mod.id)?.updateNotice?.url == "https://example.com/update" }
    }

    @Test
    fun dynamicCodeIsBlockedLikeOnLxMobile() = runBlocking {
        val mod = harness.install(script("""
            const attempts = [() => eval('1'), () => Function('return 1')(), () => new Function('return 1')(),
              () => (function* () {}).constructor('yield 1'), () => (async () => {}).constructor('1')]
            const blocked = attempts.filter((run) => { try { run(); return false } catch { return true } }).length
            lx.on('request', async () => 'https://example.com/' + blocked + '/' + ((() => {}) instanceof Function))
            lx.send('inited', { sources: { wy: { type: 'music', actions: ['musicUrl'], qualitys: ['320k'] } } })
        """))
        assertEquals("https://example.com/5/true", ask(mod.id).text())
    }

    private fun aes(transformation: String, iv: Boolean): ByteArray {
        val key = javax.crypto.spec.SecretKeySpec("0123456789abcdef".toByteArray(), "AES")
        val cipher = javax.crypto.Cipher.getInstance(transformation)
        if (iv) cipher.init(1, key, javax.crypto.spec.IvParameterSpec("0123456789abcdef".toByteArray())) else cipher.init(1, key)
        return cipher.doFinal("hello".toByteArray())
    }
}
