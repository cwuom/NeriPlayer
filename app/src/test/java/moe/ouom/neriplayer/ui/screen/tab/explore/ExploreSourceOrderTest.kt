package moe.ouom.neriplayer.ui.screen.tab.explore

import moe.ouom.neriplayer.ui.screen.mod.source.ModSourceEntry
import moe.ouom.neriplayer.ui.screen.mod.source.modSourceOrderAfterReorder
import moe.ouom.neriplayer.ui.screen.mod.source.modSourcesInOrder
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource.BILIBILI
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource.LINK_RECOGNITION
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource.MODS
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource.NETEASE
import moe.ouom.neriplayer.ui.viewmodel.tab.SearchSource.YOUTUBE_MUSIC
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExploreSourceOrderTest {
    @Test
    fun `saved sources come first and new ones keep their default place behind them`() {
        assertEquals(
            listOf(MODS, BILIBILI, NETEASE, YOUTUBE_MUSIC, LINK_RECOGNITION),
            exploreSearchSourceDisplayOrder(
                isInternational = false, youtubeEnabled = true, modsEnabled = true,
                customOrder = listOf("mods", "bilibili", "gone", "mods")
            )
        )
    }

    @Test
    fun `a hidden source keeps its place while the others move`() {
        val saved = listOf("youtube_music", "mods", "netease", "bilibili", "my_music", "links")
        val visible = exploreSearchSourceDisplayOrder(isInternational = true, youtubeEnabled = false, customOrder = saved)
        assertEquals(listOf(NETEASE, BILIBILI, LINK_RECOGNITION), visible)

        val order = exploreSourceOrderAfterReorder(true, saved, listOf(LINK_RECOGNITION, NETEASE, BILIBILI))

        assertEquals(listOf("youtube_music", "mods", "links", "netease", "my_music", "bilibili"), order)
    }

    @Test
    fun `nothing is saved before the saved order has been read`() {
        assertNull(exploreSourceOrderAfterReorder(false, null, listOf(BILIBILI, NETEASE)))
    }

    @Test
    fun `storage keys are fixed and unique`() {
        assertEquals(
            listOf("youtube_music", "netease", "bilibili", "my_music", "mods", "links"),
            SearchSource.entries.map { it.storageKey }
        )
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
