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
import moe.ouom.neriplayer.mod.pack.ModArchive
import moe.ouom.neriplayer.mod.pack.ModPackage
import org.junit.Assert.assertEquals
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

    /** 一时读不出来不等于没有模组，写回去就真的没有了 */
    @Test
    fun anIndexThatCouldNotBeReadIsLeftAlone() {
        store.saveAll(listOf(mod))
        val saved = index.readText()
        index.delete()
        File(index, "occupied").mkdirs()
        val next = ModStore(folder.root)
        assertEquals(emptyList<InstalledMod>(), next.loadAll())
        index.deleteRecursively()
        index.writeText(saved)
        assertThrows(IOException::class.java) { next.saveAll(emptyList()) }
        assertEquals(saved, index.readText())
        assertEquals(listOf(mod.id), next.loadAll().map(InstalledMod::id))
        next.saveAll(emptyList())
        assertEquals("it could be read this time", emptyList<JsonObject>(), records())
    }

    @Test
    fun aBrokenIndexIsKeptAsACopy() {
        index.writeText("not json")
        assertEquals(emptyList<InstalledMod>(), store.loadAll())
        assertEquals("not json", File(folder.root, "index.broken.json").readText())
    }

    private fun ModStore.write(code: ModPackage, installed: ModPackage? = null) =
        writeCode(mod.id, code, installed?.let { checkNotNull(findCode(mod.id, it.sha256)) { "the installed version is gone" } })

    /** 磁盘上还找得到的几版，依次是 [versions] 里的第几个 */
    private fun kept(vararg versions: ModPackage) = versions.indices.filter { store.findCode(mod.id, versions[it].sha256) != null }
    private fun stored() = File(folder.root, mod.id).list().orEmpty().sorted()

    @Test
    fun codeCanBePutBackWhenTheIndexWasNotSaved() {
        val (one, two, three) = listOf("one", "two", "three").map(ModPackage::ofScript)
        store.write(one).restore()
        assertEquals(emptyList<Int>(), kept(one))

        store.write(one).keep()
        store.write(two, installed = one).keep()
        store.write(three, installed = two).restore()
        assertEquals(listOf(0, 1), kept(one, two, three))
        assertEquals("one", store.earlierCode(mod.id, two.sha256)?.script)
        store.deleteCode(mod.id)
        assertEquals(emptyList<Int>(), kept(one, two, three))
        assertTrue(File(folder.root, mod.id).exists())
    }

    /** 写到一半断电，既不能丢掉装着的那份，也不能丢掉再往前的那份 */
    @Test
    fun powerLossLosesNoVersion() {
        val (one, two, three, four) = listOf("one", "two", "three", "four").map(ModPackage::ofScript)
        store.write(one).keep()
        store.write(two, installed = one).keep()
        store.write(three, installed = two)
        assertEquals(listOf(0, 1, 2), kept(one, two, three))
        store.write(four, installed = two).keep()
        assertEquals(listOf(1, 3), kept(one, two, three, four))
        assertEquals("two", store.earlierCode(mod.id, four.sha256)?.script)
    }

    /** 单个脚本和包可以互相更新，换下来的那种写法不留在磁盘上，撤销时也分得清 */
    @Test
    fun aScriptBecomesAPackageAndBack() {
        val script = ModPackage.ofScript("one")
        val pack = script.with("lib/a.js", "export default 1")
        store.write(script).keep()
        store.write(pack, installed = script).restore()
        assertEquals(listOf("mod.js"), stored())
        store.write(pack, installed = script).keep()
        assertEquals(listOf("mod.previous.js", "mod.zip"), stored())
        store.write(script, installed = pack)
        assertEquals("both are there until the index is written", listOf(0, 1), kept(script, pack))
        store.write(script, installed = pack).keep()
        assertEquals(listOf("mod.js", "mod.previous.zip"), stored())
        assertEquals(pack.sizes, store.earlierCode(mod.id, script.sha256)?.whole()?.sizes)
    }

    /** 索引和表都对得上，内容却被换过的文件，读的时候才看得出来 */
    @Test
    fun aChangedFileInsideAPackageIsRefused() {
        val pack = ModPackage.of(mapOf("mod.js" to "one".toByteArray(), "assets/a.png" to byteArrayOf(1, 2, 3)))
        store.write(pack).keep()
        val file = File(folder.root, "${mod.id}/mod.zip")
        file.writeBytes(ModArchive.write(mapOf("mod.js" to "one".toByteArray(), "assets/a.png" to byteArrayOf(3, 2, 1)), pack.index))
        val code = checkNotNull(store.findCode(mod.id, pack.sha256))
        assertEquals("one", code.script)
        assertThrows(IOException::class.java) { code.read("assets/a.png") }
        assertNull(code.read("assets/b.png"))
        file.writeBytes(byteArrayOf(0))
        assertNull("a broken file is not the installed one", store.findCode(mod.id, pack.sha256))
    }
}
