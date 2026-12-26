package moe.ouom.neriplayer.ui.bigscreen.library

import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.ui.screen.mod.source.ModSourceEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class BigModSectionsTest {
    private val page = ModPageLink("a.b", ModPageTarget("notes"))

    /** 电视和车机不画模组的页面，列出来只会一直报错 */
    @Test
    fun `only sources that list playlists themselves get a section`() {
        val mods = listOf(
            ModSourceEntry("a.b", "Source", setOf("search", "playlists")),
            ModSourceEntry("a.b/library/notes", "Notes", setOf("playlists"), page = page),
            ModSourceEntry("c.d", "Page instead", setOf("search"), places = mapOf("library" to page)),
            ModSourceEntry("e.f", "Both", setOf("playlists"), places = mapOf("library" to page))
        )
        assertEquals(listOf("mod:a.b", "mod:e.f"), bigModSections(mods).map { it.key })
    }
}
