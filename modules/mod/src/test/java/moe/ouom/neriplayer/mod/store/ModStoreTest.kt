package moe.ouom.neriplayer.mod.store

import java.io.File
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModStoreTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val store by lazy { ModStore(folder.root) }
    private val index get() = File(folder.root, "index.json")
    private val mod = InstalledMod(ModManifestParser.parse(ModTestHarness.neri("")), "abc", enabled = true)

    private fun records() = Json.parseToJsonElement(index.readText()).jsonArray.map { it.jsonObject }

    /** 换回旧版本时，新版本写下的模组这一版读不懂 */
    @Test
    fun aModFromANewerVersionIsKeptAside() {
        store.saveAll(listOf(mod))
        val strange = JsonObject(mapOf("manifest" to JsonObject(mapOf("id" to JsonPrimitive("com.example.new"))), "kind" to JsonPrimitive(9), "enabled" to JsonPrimitive(true)))
        index.writeText(JsonArray(records() + strange).toString())

        assertEquals(listOf(mod.id), store.loadAll().map(InstalledMod::id))
        store.saveAll(emptyList())
        assertEquals("its record survives every save", listOf(strange), records())

        assertEquals(1, store.disableForeign(listOf(mod)))
        assertEquals(0, store.disableForeign(listOf(mod)))
        assertEquals(listOf(JsonPrimitive(true), JsonPrimitive(false)), records().map { it["enabled"] })
    }

    /** 索引没写成功，什么都不能算已经改过 */
    @Test
    fun aFailedSaveForgetsNothing() {
        val strange = JsonObject(mapOf("manifest" to JsonObject(mapOf("id" to JsonPrimitive(mod.id))), "kind" to JsonPrimitive(9)))
        index.writeText(JsonArray(listOf(strange)).toString())
        store.loadAll()
        index.delete()
        File(index, "occupied").mkdirs()
        assertThrows(IOException::class.java) { store.saveAll(listOf(mod)) }
        assertThrows(IOException::class.java) { store.disableForeign(emptyList()) }
        index.deleteRecursively()
        assertEquals("turning it off is tried again", 1, store.disableForeign(emptyList()))
        assertEquals(listOf(JsonObject(strange + ("enabled" to JsonPrimitive(false)))), records())
    }

    @Test
    fun aBrokenIndexIsKeptAsACopy() {
        index.writeText("not json")
        assertEquals(emptyList<InstalledMod>(), store.loadAll())
        assertEquals("not json", File(folder.root, "index.broken.json").readText())
    }

    @Test
    fun aScriptCanBePutBackWhenTheIndexWasNotSaved() {
        val first = store.writeScript(mod.id, "one")
        first.restore()
        assertFalse(File(folder.root, "${mod.id}/mod.js").exists())

        store.writeScript(mod.id, "one")
        store.writeScript(mod.id, "two")
        store.writeScript(mod.id, "three").restore()
        assertEquals("two", store.readScript(mod.id))
        assertEquals("one", store.readPreviousScript(mod.id))
        store.deleteScript(mod.id)
        assertNull(store.readPreviousScript(mod.id))
        assertTrue(File(folder.root, mod.id).exists())
    }
}
