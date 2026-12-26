package moe.ouom.neriplayer.ui.bigscreen.library

import kotlinx.serialization.json.JsonObject
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.manifest.ModBarButton
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.page.PlacedButton
import moe.ouom.neriplayer.ui.screen.mod.source.ModSourceEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class BigModSectionsTest {
    private val page = ModPageLink("a.b", ModPageTarget("notes"))

    private fun button(id: String, target: ModPageTarget?) =
        PlacedButton("a.b", "Mod", ModBarButton(id, ModBars.LIBRARY, id, page = target))

    /** 音源用自己的页面代替歌单时画那个页面，和手机上一样 */
    @Test
    fun `a page takes the place of the playlists`() {
        val sources = listOf(
            ModSourceEntry("a.b", "Source", setOf("search", "playlists")),
            ModSourceEntry("a.b/library/notes", "Notes", setOf("playlists"), page = page),
            ModSourceEntry("c.d", "Page instead", setOf("search"), places = mapOf("library" to page)),
            ModSourceEntry("e.f", "Search only", setOf("search"))
        )
        val sections = bigModSections(sources, emptyList())
        assertEquals(listOf("mod:a.b", "mod:a.b/library/notes", "mod:c.d"), sections.map { it.key })
        assertEquals(listOf(null, page, page), sections.map { it.page })
    }

    /** 同一页已经是一个分类时，打开它的按钮不用再占一个 */
    @Test
    fun `buttons that open a page become sections of their own`() {
        val tab = ModSourceEntry("a.b/library/notes", "Notes", emptySet(), page = page)
        val album = ModPageTarget(album = JsonObject(emptyMap()))
        val buttons = listOf(button("notes", page.target), button("stats", ModPageTarget("stats")), button("run", null), button("album", album))
        val sections = bigModSections(listOf(tab), buttons)
        assertEquals(listOf(page, ModPageLink("a.b", ModPageTarget("stats")), null), sections.map { it.page })
        assertEquals(listOf("run", "album"), sections.last().buttons.map { it.button.id })
        assertEquals(sections.size, sections.distinctBy { it.key }.size)
    }
}
