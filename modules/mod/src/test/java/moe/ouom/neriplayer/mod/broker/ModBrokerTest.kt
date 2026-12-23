package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.FakeServices
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.store.InstalledMod
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** 隔离进程发来的消息不可信，这里直接向入口发送脚本层不会发出的内容 */
class ModBrokerTest {
    private val services = FakeServices()
    private val data = object : ModPrivateData {
        var stored = JsonObject(emptyMap())
        override fun read(modId: String) = stored
        override fun update(modId: String, change: (JsonObject) -> JsonObject) { stored = change(stored) }
        override fun session(modId: String): JsonElement = JsonPrimitive("session of $modId")
    }
    private val manifest = ModManifestParser.parse(
        neri("", "permission player.control", "permission ui.toast", "permission storage")
    )
    private var mod: InstalledMod? = InstalledMod(manifest, "", enabled = true, grants = manifest.permissions.toSet())
    private val broker = ModBroker({ id -> mod?.takeIf { it.id == id } }, services, ModHttp(OkHttpClient(), LocalConnections { false }), data)

    private fun send(operation: String, input: JsonElement = JsonNull): JsonElement =
        runBlocking { broker.handle(manifest.id, operation, input) }

    private fun refusal(operation: String, input: JsonElement = JsonNull): String? =
        assertThrows(IOException::class.java) { send(operation, input) }.message

    @Test
    fun onlyKnownOperationsOfARunningModAreAnswered() {
        send("player.pause")
        assertEquals(listOf("pause"), services.calls)
        assertEquals("unknown operation: files.read", refusal("files.read"))
        mod = mod?.copy(enabled = false)
        assertEquals("mod is not running", refusal("player.pause"))
        mod = null
        assertEquals("mod is not running", refusal("player.pause"))
        assertEquals(1, services.calls.size)
    }

    @Test
    fun aPermissionTurnedOffOrNeverRequestedIsRefused() {
        assertEquals(
            ModPermission.Account,
            assertThrows(ModDeniedException::class.java) { send("account.session") }.permission
        )
        mod = mod?.copy(grants = mod?.grants.orEmpty() - ModPermission.PlayerControl.id)
        assertEquals(
            ModPermission.PlayerControl,
            assertThrows(ModDeniedException::class.java) { send("player.next") }.permission
        )
        assertEquals(emptyList<String>(), services.calls)
    }

    @Test
    fun malformedArgumentsAreRefused() {
        send("player.seek", buildJsonObject { put("positionMs", -5) })
        assertEquals(listOf("seek:0"), services.calls)
        for (input in listOf(JsonNull, buildJsonObject { put("other", 1) }, buildJsonObject { put("positionMs", "soon") })) {
            assertEquals("invalid position", refusal("player.seek", input))
        }
        assertEquals("missing argument: message", refusal("ui.toast"))
        assertEquals("missing argument: message", refusal("ui.toast", buildJsonObject { put("message", JsonNull) }))
        assertEquals("missing argument: message", refusal("ui.toast", buildJsonObject { put("message", JsonObject(emptyMap())) }))
    }

    @Test
    fun privateDataHasASizeLimit() {
        send("storage.set", buildJsonObject { put("key", "a"); put("value", 1) })
        assertEquals("storage is full", refusal("storage.set", buildJsonObject { put("key", "b"); put("value", "x".repeat(1024 * 1024)) }))
        send("storage.set", buildJsonObject { put("key", "c") })
        assertEquals(JsonNull, data.stored["c"])
        assertEquals(setOf("a", "c"), data.stored.keys)
    }
}
