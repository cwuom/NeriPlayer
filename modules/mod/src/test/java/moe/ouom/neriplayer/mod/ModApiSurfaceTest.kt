package moe.ouom.neriplayer.mod

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.manifest.ModSettingType
import moe.ouom.neriplayer.mod.ui.TextOverrides
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 公开接口的清单，防止应用更新时弄坏已经发布的模组
 *
 * `api-level-1.txt` 里的名字发布以后不能删也不能改。新增接口时把名字补进去，同时更新 docs/mod
 */
class ModApiSurfaceTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val published = checkNotNull(javaClass.getResource("/api-level-1.txt")).readText()
        .lines().map(String::trim).filterNot { it.isEmpty() || it.startsWith("#") }

    @Test
    fun publishedNamesStayExactlyAsTheyWere() = runBlocking {
        HostEngine.require()
        ModTestHarness(folder.root).use { harness ->
            harness.install(
                neri(
                    """
                    const names = []
                    const walk = (value, path) => {
                      for (const key of Object.keys(value)) {
                        const next = value[key]
                        names.push(path + key)
                        if (next !== null && ['object', 'function'].includes(typeof next)) walk(next, path + key + '.')
                      }
                    }
                    neri.menu({ id: 'names', title: 'x', onClick: () => { walk(neri, 'neri.'); return names } })
                    """.trimIndent(),
                    "permission ui.menu"
                )
            )
            val answer = harness.manager.call(ID, "menu.names", buildJsonObject { put("song", JsonNull) }, ModPermission.Menu)
            val names = (answer as JsonArray).map { it.text().orEmpty() }
            assertEquals(published.filter { it.startsWith("neri.") }.sorted(), names.sorted())
        }
    }

    @Test
    fun everyFeatureNameIsAnsweredByHas() = runBlocking {
        HostEngine.require()
        ModTestHarness(folder.root).use { harness ->
            val features = published.filter { it.startsWith("feature ") }.map { it.removePrefix("feature ") }
            assertTrue(features.isNotEmpty())
            harness.install(neri("console.log(${features.joinToString(",") { "neri.has('$it')" }}, neri.has('something.later'))"))
            assertEquals(features.joinToString(" ") { "true" } + " false", harness.log(ID))
        }
    }

    @Test
    fun permissionsAndSettingTypesKeepTheirNames() {
        assertEquals(published.filter { it.startsWith("permission ") }, ModPermission.entries.map { "permission ${it.id}" })
        assertEquals(published.filter { it.startsWith("setting ") }, ModSettingType.entries.map { "setting ${it.name.lowercase()}" })
        assertEquals(listOf("mod_", "mcp_"), TextOverrides.PROTECTED_PREFIXES)
    }

    @Test
    fun typeDeclarationsMentionEveryPublishedName() {
        val types = File(System.getProperty("neri.mod.assets"), "neri-mod.d.ts").readText()
        val words = published.map { it.removePrefix("neri.").substringAfterLast('.').substringAfterLast(' ') } +
            published.filter { it.startsWith("feature ") }.map { it.removePrefix("feature ") }
        words.distinct().filterNot { Regex("\\b${Regex.escape(it)}\\b").containsMatchIn(types) }
            .let { assertTrue("missing in neri-mod.d.ts: $it", it.isEmpty()) }
    }

    @Test
    fun typeDeclarationsUseNoTypeThatIsNotDeclared() {
        val types = File(System.getProperty("neri.mod.assets"), "neri-mod.d.ts").readText()
            .replace(Regex("(?s)/\\*.*?\\*/|//[^\n]*|'[^'\n]*'"), "")
        val declared = Regex("\\b(?:interface|type|class|namespace)\\s+(\\w+)").findAll(types).map { it.groupValues[1] } +
            Regex("<([A-Z]\\w*)(?:\\s+extends|\\s*=|>)").findAll(types).map { it.groupValues[1] }.filter { it.length == 1 }
        val used = Regex("(?<![\\w.])[A-Z]\\w*(?=\\s*(?:[|<>\\[\\]{})(,;&]|$))", RegexOption.MULTILINE).findAll(types).map { it.value }
        assertEquals(emptySet<String>(), used.toSet() - declared.toSet() - BUILT_IN_TYPES)
    }

    private companion object {
        val BUILT_IN_TYPES = setOf("Promise", "Record", "Partial", "Error", "Uint8Array", "ArrayBuffer", "ArrayBufferView", "URLSearchParams", "Pick", "Omit", "Exclude")
    }
}
