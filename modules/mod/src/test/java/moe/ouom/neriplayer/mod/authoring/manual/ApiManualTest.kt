package moe.ouom.neriplayer.mod.authoring.manual

import java.io.File
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.authoring.ScriptApi
import moe.ouom.neriplayer.mod.authoring.ScriptProblemKind
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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

    private fun authoring(language: String) = ModAuthoring({ File("src/main/assets/mod", it).readText() }, { language })

    private fun topic(name: String) = checkNotNull(manual.find(name)) { name }

    /** 接口清单里加了新的内容，这里就会提醒把说明也写上 */
    @Test
    fun everythingAModCanUseIsExplained() {
        val api = ScriptApi.parse(File("src/main/assets/mod/api.json").readText())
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

    /** 例子是要被照抄的，每一个都真的装上运行一遍 */
    @Test
    fun everyExampleRuns() = runBlocking {
        HostEngine.require()
        val answer = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"stargazers_count":1}""".toResponseBody()).build()
        }.build()
        for (language in listOf("zh", "en")) {
            val authoring = authoring(language)
            val desk = authoring.desk()
            for (topic in authoring.manual().topics) {
                val source = authoring.manual().build(topic, "com.example.sample") ?: continue
                assertEquals(topic.name, emptyList<ScriptProblemKind>(), desk.review(desk.glance(source)).problems.map { it.kind })
                ModTestHarness(File(folder.root, "$language-${topic.name}"), httpClient = answer, tunnelled = true).use { harness ->
                    val mod = harness.install(source)
                    if (topic.run) harness.manager.pressSetting(mod.id, "run")
                    assertTrue(topic.name + harness.manager.find(mod.id)!!.haltMessage, harness.manager.find(mod.id)!!.running)
                    assertEquals(topic.name, emptyList<String>(), harness.manager.logs.of(mod.id).filter { it.level == 'e' && topic.name != "console.error" }.map { it.message })
                }
            }
        }
    }

    @Test
    fun aTopicOpensIntoItsFieldsStepByStep() {
        val source = manual.parts(topic("neri.source")).single()
        assertEquals(ApiRole.Takes to "definition", source.role to source.name)
        val login = source.entries.first { it.name == "login" }
        val fields = manual.parts(login).single()
        assertEquals(listOf("hint", "fields", "submit", "logout"), fields.entries.map { it.name })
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
        val pressed = checkNotNull(manual.build(topic("neri.http.fetch"), "com.example.a"))
        assertTrue(pressed, "@permission network api.github.com" in pressed && "neri.settings.onClick('run'" in pressed)
        assertFalse("onClick('run'" in checkNotNull(manual.build(topic("neri.menu"), "com.example.a")))
    }
}
