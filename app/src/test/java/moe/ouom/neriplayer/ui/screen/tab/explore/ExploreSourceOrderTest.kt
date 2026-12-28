package moe.ouom.neriplayer.ui.screen.tab.explore

import moe.ouom.neriplayer.ui.screen.mod.source.ModSourceEntry
import moe.ouom.neriplayer.ui.screen.mod.source.modSourceOrderAfterReorder
import moe.ouom.neriplayer.ui.screen.mod.source.modSourcesInOrder
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource.BILIBILI
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource.LINK_RECOGNITION
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource.NETEASE
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource.NETEASE_PODCAST
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource.YOUTUBE_MUSIC
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ExploreSourceOrderTest {
    @Test
    fun `saved sources come first and new ones keep their default place behind them`() {
        assertEquals(
            listOf(SearchSource.Mod("test.a"), SearchSource.Mod("test.b"), BILIBILI, NETEASE, NETEASE_PODCAST, YOUTUBE_MUSIC, LINK_RECOGNITION),
            exploreSearchSourceDisplayOrder(
                isInternational = false, youtubeEnabled = true, modTabs = listOf("test.a", "test.b"),
                customOrder = listOf("mods", "bilibili", "gone", "mods")
            )
        )
    }

    @Test
    fun `a hidden source keeps its place while the others move`() {
        val saved = listOf("youtube_music", "mods", "netease", "bilibili", "my_music", "links")
        val visible = exploreSearchSourceDisplayOrder(isInternational = true, youtubeEnabled = false, customOrder = saved)
        assertEquals(listOf(NETEASE, BILIBILI, LINK_RECOGNITION, NETEASE_PODCAST), visible)

        val order = exploreSourceOrderAfterReorder(true, saved, listOf(LINK_RECOGNITION, NETEASE, BILIBILI), emptySet())

        assertEquals(listOf("youtube_music", "mods", "links", "netease", "my_music", "bilibili", "netease_podcast"), order)
    }

    @Test
    fun `nothing is saved before the saved order has been read`() {
        assertNull(exploreSourceOrderAfterReorder(false, null, listOf(BILIBILI, NETEASE), emptySet()))
    }

    @Test
    fun `storage keys are fixed and unique`() {
        assertEquals(
            listOf("youtube_music", "netease", "netease_podcast", "bilibili", "my_music", "links"),
            SearchSource.entries.map { it.storageKey }
        )
        assertEquals("mod:test.a", SearchSource.Mod("test.a").storageKey)
    }

    @Test
    fun `a mod that is off gets its place back when it is on again`() {
        val saved = listOf("mod:test.a", "netease", "mod:test.b", "bilibili")
        val visible = exploreSearchSourceDisplayOrder(false, youtubeEnabled = false, modTabs = listOf("test.b"), customOrder = saved)
        assertEquals(listOf(NETEASE, SearchSource.Mod("test.b"), BILIBILI, NETEASE_PODCAST, LINK_RECOGNITION), visible)

        val order = exploreSourceOrderAfterReorder(
            false, saved, listOf(SearchSource.Mod("test.b"), NETEASE, BILIBILI, LINK_RECOGNITION), setOf("test.a", "test.b")
        )
        val back = exploreSearchSourceDisplayOrder(
            false, youtubeEnabled = false, modTabs = listOf("test.a", "test.b"), customOrder = order.orEmpty()
        )
        assertEquals(listOf(SearchSource.Mod("test.a"), SearchSource.Mod("test.b"), NETEASE, BILIBILI, NETEASE_PODCAST, LINK_RECOGNITION), back)

        val uninstalled = exploreSourceOrderAfterReorder(false, saved, visible, setOf("test.b"))
        assertFalse(uninstalled.orEmpty().any { it.endsWith("test.a") })
    }

    @Test
    fun `mod sources follow the saved order and new ones go last`() {
        val sources = listOf("a", "b", "c").map { ModSourceEntry(it, it.uppercase(), setOf("search")) }
        assertEquals(listOf("c", "a", "b"), modSourcesInOrder(sources, listOf("c", "gone", "a")).map { it.id })
        assertEquals(listOf("a", "b", "c"), modSourcesInOrder(sources, emptyList()).map { it.id })
    }

    @Test
    fun `reordering mod sources forgets uninstalled mods and leaves the rest alone`() {
        assertEquals(
            listOf("c", "hidden", "a", "b"),
            modSourceOrderAfterReorder(
                installed = listOf("a", "b", "c", "hidden"), order = listOf("gone", "a", "hidden", "b"), visible = listOf("c", "a", "b")
            )
        )
    }
}
