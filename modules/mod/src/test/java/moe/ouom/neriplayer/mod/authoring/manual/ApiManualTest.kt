package moe.ouom.neriplayer.mod.authoring.manual

import java.io.File
import java.io.IOException
import java.net.InetAddress
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.authoring.script.ScriptApi
import moe.ouom.neriplayer.mod.authoring.script.ScriptProblemKind
import moe.ouom.neriplayer.mod.authoring.project.ScriptProject
import moe.ouom.neriplayer.mod.pack.PackPaths
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApiManualTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val manual = authoring("zh").manual()

    private fun authoring(language: String) = ModAuthoring({ File(System.getProperty("neri.mod.assets"), it).readText() }, { language })

    private fun topic(name: String) = checkNotNull(manual.find(name)) { name }

    /** 接口清单里加了新的内容，这里就会提醒把说明也写上 */
    @Test
    fun everythingAModCanUseIsExplained() {
        val api = ScriptApi.parse(File(System.getProperty("neri.mod.assets"), "api.json").readText())
        val calls = api.calls.filter { it.call != null || api.membersOf(it.name).isEmpty() }.map { it.name }
        val words = (api.words("#events") + api.words("#hooks")).map { it.name }
        val header = api.tags.map { "@${it.name}" } + api.settings.map { "@setting ${it.name}" } + api.permissions().map { "@permission ${it.name}" }
        assertEquals((calls + words + header).sorted(), manual.topics.map(ApiTopic::name).sorted())
        for (language in listOf("zh", "en")) {
            val groups = authoring(language).manual().groups
            val texts = groups.flatMap { group -> listOf(group.title, group.about) + group.topics.map(ApiTopic::about) }
            assertTrue(texts.none(String::isBlank))
            val all = texts + groups.flatMap { group -> group.topics.flatMap { listOf(it.more, it.code) } }
            assertEquals(emptyList<String>(), all.filter { "{{" in it || "}}" in it })
        }
    }

    /** 例子是要被照抄的，每一个都真的装上运行一遍。请求发给本机上扮演公网的服务器，没有网络也能跑 */
    @Test
    fun everyExampleRuns() = withPublicServer("api.github.com") { client, port ->
        HostEngine.require()
        for (language in listOf("zh", "en")) {
            val authoring = authoring(language)
            val desk = authoring.desk()
            for (topic in authoring.manual().topics) {
                val code = authoring.manual().build(topic, "com.example.sample") ?: continue
                assertEquals(topic.name, emptyList<ScriptProblemKind>(), desk.review(ScriptProject.of(code)).map { it.kind })
                val local = code.with(PackPaths.ENTRY, code.script.replace("https://api.github.com/", "https://api.github.com:$port/"))
                ModTestHarness(File(folder.root, "$language-${topic.name}"), httpClient = client, tunnelled = true).use { harness ->
                    val mod = harness.install(local)
                    try {
                        if (topic.run) harness.manager.pressSetting(mod.id, "run")
                    } catch (error: IOException) {
                        throw AssertionError("${topic.name}: ${error.message}", error)
                    }
                    assertTrue(topic.name + harness.manager.find(mod.id)!!.haltMessage, harness.manager.find(mod.id)!!.running)
                    assertEquals(topic.name, emptyList<String>(), harness.manager.logs.of(mod.id).filter { it.level == 'e' && topic.name != "console.error" }.map { it.message })
                }
            }
        }
    }

    /** 开着 VPN 时，有证书的域名才算公网，所以用一张自签证书扮演 [host] */
    private fun withPublicServer(host: String, run: suspend (OkHttpClient, Int) -> Unit) {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName(host).build()
        val serverSide = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val trusting = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val client = OkHttpClient.Builder().dns { listOf(InetAddress.getByName("127.0.0.1")) }
            .sslSocketFactory(trusting.sslSocketFactory(), trusting.trustManager).build()
        MockWebServer().use { server ->
            server.useHttps(serverSide.sslSocketFactory())
            server.protocols = listOf(Protocol.HTTP_1_1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) =
                    MockResponse.Builder().addHeader("Content-Type", "application/json").body("""{"stargazers_count":1}""").build()
            }
            server.start()
            runBlocking { run(client, server.port) }
        }
    }

    @Test
    fun aTopicOpensIntoItsFieldsStepByStep() {
        val source = manual.parts(topic("neri.source")).single()
        assertEquals(ApiRole.Takes to "definition", source.role to source.name)
        val login = source.entries.first { it.name == "login" }
        val fields = manual.parts(login).single()
        assertEquals(listOf("hint", "fields", "submit", "qr", "web", "refresh", "refreshHours", "logout"), fields.entries.map { it.name })
        assertEquals(ApiRole.Returns, manual.parts(fields.entries[2]).single().role)

        val hook = manual.parts(topic("playback.resolve"))
        assertEquals(listOf(ApiRole.Takes, ApiRole.Returns), hook.map(ApiPart::role))
        assertEquals("algorithm", manual.parts(topic("neri.crypto.hmac")).single().name)
        val users = manual.parts(topic("@permission player.read")).single()
        assertEquals(ApiRole.NeededBy, users.role)
        assertTrue(users.entries.map { it.name }.containsAll(listOf("neri.player.current", "player.track")))
    }

    @Test
    fun searchLooksAtNamesFirstAndThenInside() {
        assertEquals("neri.player.seek", manual.search("seek").first().name)
        assertEquals("neri.ui.toast", manual.search(" TOAST ").first().name)
        assertTrue(manual.search("歌单 新建").any { it.name == "neri.library.create" })
        assertTrue("a field of the source", manual.search("romanized").any { it.name == "neri.source" })
        assertEquals(emptyList<ApiTopic>(), manual.search("  "))
        assertEquals(emptyList<ApiTopic>(), manual.search("没有这种东西"))
    }

    @Test
    fun theTextForAssistantsHoldsEveryLevel() {
        val text = authoring("en").manual().let { it.describe(it.find("neri.source")!!) }
        for (expected in listOf("@permission source", "login (@permission account)", "placeholder", "hasMore", "neri.source({")) assertTrue(expected, expected in text)
        val icon = manual.describe(topic("neri.ui.icon"))
        assertTrue("shapes that contain themselves are written once", icon.length < 3_000 && "evenOdd" in icon)
        assertTrue("aes-128-cbc, aes-256-cbc" in manual.describe(topic("neri.crypto.aesEncrypt")))
    }

    @Test
    fun onlyExamplesThatRunBecomeMods() {
        assertNull(manual.build(topic("lx.on"), "com.example.a"))
        assertNull(manual.build(topic("@name"), "com.example.a"))
        val pressed = checkNotNull(manual.build(topic("neri.http.fetch"), "com.example.a")).script
        assertTrue(pressed, "@permission network api.github.com" in pressed && "neri.settings.onClick('run'" in pressed)
        assertFalse("onClick('run'" in checkNotNull(manual.build(topic("neri.menu"), "com.example.a")).script)
    }
}
