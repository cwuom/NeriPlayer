package moe.ouom.neriplayer.ui.screen.mod.source

import moe.ouom.neriplayer.mod.audio.LxPlatform
import moe.ouom.neriplayer.mod.manifest.LxSourceSpec
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModSourcesTest {
    private val names = LxSourceNames(
        "洛雪音源", mapOf(LxPlatform.QQMusic to "QQ 音乐", LxPlatform.Kugou to "酷狗", LxPlatform.NetEase to "网易云")
    )

    private fun script(name: String, vararg platforms: String): InstalledMod {
        val manifest = ModManifestParser.parse("/*!\n * @name $name\n */")
        return InstalledMod(
            manifest, sha256 = name, enabled = true, grants = manifest.requestedPermissions.mapTo(HashSet()) { it.id },
            contributions = ModContributions(lxSources = platforms.associateWith { LxSourceSpec(it, listOf("320k")) })
        )
    }

    private val mod = InstalledMod(
        ModManifestParser.parse("/**\n * @neri 1\n * @id a.b\n * @name Demo\n * @permission source\n */"), sha256 = "", enabled = true,
        grants = setOf("source"), contributions = ModContributions(source = ModSourceSpec("Demo", methods = listOf("search")))
    )

    /** 导入脚本以后探索页看不到它，是用户第一次试用时遇到的问题 */
    @Test
    fun anImportedScriptBringsThePlatformsItSupports() {
        val sources = modSources(listOf(script("星尘音乐源", "wy", "kw", "tx")), names)
        assertEquals(listOf("neri.lx/tx" to "QQ 音乐", "neri.lx/wy" to "网易云"), sources.map { it.id to it.name })
        assertEquals("the tab carries the script's own name", setOf("星尘音乐源"), sources.map { it.family }.toSet())
        assertTrue(sources.all { it.supports("search", "explore") })
        assertFalse(sources.any { it.supports("playlists") })
    }

    @Test
    fun severalScriptsShareOneSetOfPlatforms() {
        val sources = modSources(listOf(script("a", "tx"), mod, script("b", "tx", "kg")), names)
        assertEquals(listOf("Demo", "QQ 音乐", "酷狗"), sources.map { it.name })
        assertEquals(listOf("Demo", "洛雪音源", "洛雪音源"), sources.map { it.family })
        assertTrue(modSources(listOf(script("c", "kw", "mg")), names).isEmpty())
        assertTrue(modSources(listOf(script("d", "tx").copy(enabled = false), script("e", "tx").copy(grants = emptySet())), names).isEmpty())
    }
}
