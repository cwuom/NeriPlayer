package moe.ouom.neriplayer.ui.screen.mod.source

import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.audio.LxPlatform
import moe.ouom.neriplayer.mod.manifest.LxSourceSpec
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPageSpec
import moe.ouom.neriplayer.mod.manifest.ModPageTab
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    /** 模组自己画媒体库的那一页，仍然是音源的那一个标签，顺序和登录都跟着音源走 */
    @Test
    fun aPageForTheSourceTakesItsPlace() {
        val mine = ModPageTarget("mine")
        val grants = setOf("source", "ui.page", "ui.bar")
        val owner = mod.copy(
            manifest = mod.manifest.copy(permissions = grants.toList()), grants = grants,
            contributions = mod.contributions.copy(
                pages = listOf(ModPageSpec("mine", "Mine")),
                tabs = listOf(ModPageTab("mine", "library", mine, source = true), ModPageTab("more", "library", mine, "More"))
            )
        )
        val source = modSources(listOf(owner), names).single()
        assertEquals(ModPageLink("a.b", mine), source.pageAt("library"))
        assertNull(source.pageAt("explore"))
        assertTrue("the source itself has no playlists() to show", source.supports(*ModLibraryMethods))
        assertFalse("only the page can show something", source.answers("playlists"))
        assertTrue(source.answers("search"))
        assertEquals("the other one is a tab of its own", listOf("a.b/library/more"), modPageTabs(listOf(owner)).map { it.id })
        val withoutPages = owner.copy(grants = setOf("source"))
        assertNull(modSources(listOf(withoutPages), names).single().pageAt("library"))
    }

    @Test
    fun pagesOfModsLineUpWithTheSources() {
        val notes = ModPageTarget("notes")
        val owner = InstalledMod(
            ModManifestParser.parse("/**\n * @neri 1\n * @id a.b\n * @name Demo\n * @permission ui.page\n * @permission ui.bar\n */"), sha256 = "", enabled = true,
            grants = setOf("ui.page", "ui.bar"), contributions = ModContributions(
                pages = listOf(ModPageSpec("notes", "Notes")),
                tabs = listOf(
                    ModPageTab("notes", "library", notes), ModPageTab("new", "explore", notes, "New"), ModPageTab("lost", "library", ModPageTarget("gone"))
                )
            )
        )
        val tabs = modPageTabs(listOf(owner))
        assertEquals(listOf("a.b/library/notes" to "Notes", "a.b/explore/new" to "New"), tabs.map { it.id to it.name })
        assertEquals(ModPageLink("a.b", notes), tabs.first().page)
        assertTrue(tabs.first().supports(*ModLibraryMethods) && !tabs.first().supports(*ModExploreMethods))
        assertTrue(tabs.last().supports(*ModExploreMethods))
        assertFalse(tabs.first().answers("playlists"))
        val off = listOf(owner.copy(grants = setOf("ui.page")), owner.copy(enabled = false))
        assertTrue(modPageTabs(off).isEmpty())
        for (mod in off) assertTrue("switched off for a moment, it keeps its place", orderableSources(listOf(mod)).containsAll(listOf("a.b", "a.b/library/notes", "a.b/explore/new")))
    }
}
