package moe.ouom.neriplayer.core.mcp

import android.app.Application
import android.app.NotificationManager
import android.content.ComponentName
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import moe.ouom.neriplayer.mod.ModHost
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.ModSessionVault
import moe.ouom.neriplayer.mod.authoring.ModTrials
import moe.ouom.neriplayer.mod.broker.ModHostServices
import moe.ouom.neriplayer.mod.createModAuthoring
import moe.ouom.neriplayer.mod.createModManager
import moe.ouom.neriplayer.mod.sandbox.ModSandboxService
import moe.ouom.neriplayer.mod.workshop.ModWorkshop
import moe.ouom.neriplayer.mod.workshop.WorkshopPrompt
import moe.ouom.neriplayer.mod.workshop.WorkshopTools
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_MOCKS
import org.mockito.Mockito.mock
import org.robolectric.Shadows.shadowOf

/** 开发模组的工具只有用户打开开关以后才存在 */
@RunWith(AndroidJUnit4::class)
class ModWorkshopGateTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val allowed = MutableStateFlow(false)
    private lateinit var manager: ModManager
    private lateinit var workshop: ModWorkshop
    private lateinit var gate: ModWorkshopGate
    private lateinit var protocol: ListeningStatsProtocol

    @Before
    fun setUp() {
        // 这里不运行脚本，连不上隔离进程时语法检查直接跳过
        shadowOf(context).declareComponentUnbindable(ComponentName(context, ModSandboxService::class.java))
        val host = ModHost("test", { "en" }, mock(ModHostServices::class.java, RETURNS_MOCKS), mock(ModSessionVault::class.java), OkHttpClient())
        manager = createModManager(context, scope, host).apply { load() }
        workshop = ModWorkshop(manager, createModAuthoring(context) { "en" }, ModTrials(manager), consentWaitMillis = 0L)
        gate = ModWorkshopGate(context, scope, workshop, allowed)
        protocol = ListeningStatsProtocol({ error("not asked for") }, gate::tools)
    }

    @After
    fun tearDown() = scope.cancel()

    private fun rpc(method: String, params: String = "{}"): JsonObject = runBlocking {
        checkNotNull(protocol.reply("""{"jsonrpc":"2.0","id":1,"method":"$method","params":$params}"""))
    }

    private fun toolNames() = rpc("tools/list")["result"]!!.jsonObject["tools"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }

    private fun call(name: String, arguments: String = "{}") = rpc("tools/call", """{"name":"$name","arguments":$arguments}""")

    private fun errorCode(answer: JsonObject) = answer["error"]?.jsonObject?.get("code")?.jsonPrimitive?.int

    private fun submit(id: String) {
        val source = "/**\n * @neri 1\n * @id $id\n * @name Written by AI\n * @permission ui.toast\n */\nneri.ui.toast('hi')"
        val answer = call("mod_write", """{"source":${JsonPrimitive(source)}}""")
        assertTrue(answer.toString(), "\\\"status\\\":\\\"waiting\\\"" in answer.toString())
    }

    @Test
    fun theToolsFollowTheSwitch() {
        assertEquals(listOf("get_listening_stats"), toolNames())
        assertNull(rpc("initialize")["result"]!!.jsonObject["instructions"])
        assertEquals(-32602, errorCode(call("mod_list")))
        assertEquals(32_768, protocol.maxRequestBytes)

        allowed.value = true
        assertEquals(1 + WorkshopTools.NAMES.size, toolNames().size)
        assertNotNull(rpc("initialize")["result"]!!.jsonObject["instructions"])
        assertNull(call("mod_list")["error"])
        assertEquals("a missing argument is an error of the request", -32602, errorCode(call("mod_read")))
        assertEquals("true", call("mod_read", """{"id":"com.example.unknown"}""")["result"]!!.jsonObject["isError"]!!.jsonPrimitive.content)
        assertTrue(protocol.maxRequestBytes > 1_000_000)

        allowed.value = false
        assertEquals(listOf("get_listening_stats"), toolNames())
        assertEquals(-32602, errorCode(call("mod_list")))
    }

    /** 资料和提示词跟工具一起出现、一起消失 */
    @Test
    fun documentsAndPromptsFollowTheSwitchToo() {
        val methods = listOf("resources/list", "resources/read", "resources/templates/list", "prompts/list", "prompts/get")
        assertTrue(methods.all { errorCode(rpc(it)) == -32601 })
        assertEquals(setOf("tools"), rpc("initialize")["result"]!!.jsonObject["capabilities"]!!.jsonObject.keys)

        allowed.value = true
        assertEquals(setOf("tools", "resources", "prompts"), rpc("initialize")["result"]!!.jsonObject["capabilities"]!!.jsonObject.keys)
        val documents = rpc("resources/list")["result"]!!.jsonObject["resources"]!!.jsonArray.map { it.jsonObject["uri"]!!.jsonPrimitive.content }
        assertTrue(documents.toString(), "neri-mod://guide" in documents && "neri-mod://api/looks" in documents)
        val guide = rpc("resources/read", """{"uri":"neri-mod://guide"}""")["result"]!!.jsonObject["contents"]!!.jsonArray.single().jsonObject
        assertEquals("text/markdown", guide["mimeType"]!!.jsonPrimitive.content)
        assertTrue("## Common mistakes" in guide["text"]!!.jsonPrimitive.content)
        assertEquals(-32602, errorCode(rpc("resources/read", """{"uri":"neri-mod://nothing"}""")))

        assertEquals(WorkshopPrompt.ALL.size, rpc("prompts/list")["result"]!!.jsonObject["prompts"]!!.jsonArray.size)
        val prompt = rpc("prompts/get", """{"name":"write_mod","arguments":{"goal":"count plays"}}""")["result"]!!.jsonObject
        assertTrue("count plays" in prompt["messages"].toString())
        assertEquals("the goal is missing", -32602, errorCode(rpc("prompts/get", """{"name":"write_mod"}""")))
        assertEquals(-32602, errorCode(rpc("prompts/get", """{"name":"nothing"}""")))
    }

    @Test
    fun switchingOffDropsWhatIsStillWaiting() {
        allowed.value = true
        submit("com.example.first")
        assertEquals("com.example.first", workshop.proposals.value.single().id)
        assertFalse("nothing is installed yet", manager.mods.value.any { it.id == "com.example.first" })
        allowed.value = false
        assertTrue(workshop.proposals.value.isEmpty())

        allowed.value = true
        submit("com.example.second")
        gate.close()
        assertTrue(workshop.proposals.value.isEmpty())
        assertNull(gate.tools())
        assertEquals(0, shadowOf(context.getSystemService(NotificationManager::class.java)).size())
    }

    @Test
    fun everyToolIsNamedForTheUser() {
        val unnamed = WorkshopTools.NAMES.filterNot(moe.ouom.neriplayer.ui.component.mcp.ACTION_TEXTS::containsKey)
        assertEquals("shown as something else in the recent actions", emptyList<String>(), unnamed)
    }

    @Test
    fun theClientConfigurationIsValidJson() {
        val server = Json.parseToJsonElement(moe.ouom.neriplayer.ui.component.mcp.mcpClientConfig("http://192.0.2.1:8765/mcp", "secret"))
            .jsonObject["mcpServers"]!!.jsonObject["neriplayer"]!!.jsonObject
        assertEquals("http://192.0.2.1:8765/mcp", server["url"]!!.jsonPrimitive.content)
        assertEquals("Bearer secret", server["headers"]!!.jsonObject["Authorization"]!!.jsonPrimitive.content)
        assertEquals("adb forward tcp:8765 tcp:8765", moe.ouom.neriplayer.ui.component.mcp.usbForwardCommand("http://127.0.0.1:8765/mcp"))
    }
}
