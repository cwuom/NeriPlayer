package moe.ouom.neriplayer.ui.screen.tab.library

import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.BILI
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.FAVORITE
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.LOCAL
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.MODS
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.MY_MUSIC
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.NETEASE
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.NETEASEALBUM
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.QQMUSIC
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.YTMUSIC
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryTabOrderTest {

    @Test
    fun `international users see YouTube Music before Netease`() {
        assertEquals(
            listOf(LOCAL, FAVORITE, YTMUSIC, NETEASE, BILI, MY_MUSIC),
            libraryTabDisplayOrder(isInternational = true, youtubeEnabled = true)
        )
    }

    @Test
    fun `domestic users see Netease before YouTube Music`() {
        assertEquals(
            listOf(LOCAL, FAVORITE, NETEASE, YTMUSIC, BILI, MY_MUSIC),
            libraryTabDisplayOrder(isInternational = false, youtubeEnabled = true)
        )
    }

    @Test
    fun `disabled YouTube removes its tab for every region`() {
        val expected = listOf(LOCAL, FAVORITE, NETEASE, BILI, MY_MUSIC)

        assertEquals(expected, libraryTabDisplayOrder(isInternational = true, youtubeEnabled = false))
        assertEquals(expected, libraryTabDisplayOrder(isInternational = false, youtubeEnabled = false))
    }

    @Test
    fun `saved order goes first and tabs it does not know keep their default order`() {
        assertEquals(
            listOf(FAVORITE, BILI, LOCAL, NETEASE, YTMUSIC, MY_MUSIC),
            libraryTabDisplayOrder(
                isInternational = false,
                youtubeEnabled = true,
                customOrder = listOf("favorite", "bilibili", "unknown", "favorite", "qqmusic")
            )
        )
    }

    @Test
    fun `saved order drops YouTube Music while it is disabled`() {
        assertEquals(
            listOf(BILI, LOCAL, FAVORITE, NETEASE, MY_MUSIC),
            libraryTabDisplayOrder(
                isInternational = true,
                youtubeEnabled = false,
                customOrder = listOf("bilibili", "youtube_music")
            )
        )
    }

    @Test
    fun `mod sources add a last tab that can be moved like the others`() {
        val order = libraryTabDisplayOrder(isInternational = false, modsEnabled = true)
        assertEquals(MODS, order.last())
        assertEquals(
            listOf(MODS, LOCAL),
            libraryTabDisplayOrder(isInternational = false, customOrder = listOf("mods", "local"), modsEnabled = true).take(2)
        )
        assertFalse(MODS in libraryTabDisplayOrder(isInternational = false, customOrder = listOf("mods")))
    }

    @Test
    fun `reordering with YouTube disabled keeps its saved slot`() {
        val saved = listOf("youtube_music", "local", "favorite", "netease", "bilibili", "my_music")
        val visible = libraryTabDisplayOrder(isInternational = false, youtubeEnabled = false, customOrder = saved)

        val reordered = libraryTabOrderAfterReorder(
            isInternational = false,
            customOrder = saved,
            reorderedVisibleTabs = listOf(FAVORITE) + (visible - FAVORITE)
        )

        assertEquals(listOf("youtube_music", "favorite", "local", "netease", "bilibili", "my_music", "mods"), reordered)
    }

    @Test
    fun `nothing is saved before the saved order has been read`() {
        val reordered = libraryTabOrderAfterReorder(
            isInternational = false,
            customOrder = null,
            reorderedVisibleTabs = listOf(FAVORITE, LOCAL)
        )

        assertNull("an unread order must not be replaced by the default one", reordered)
    }

    @Test
    fun `library opens on the first ordered tab until the user picks one`() {
        val tabs = listOf(FAVORITE, LOCAL, NETEASE, BILI)

        assertEquals(0, libraryTabPageOf(tabs, null))
        assertEquals(2, libraryTabPageOf(tabs, NETEASEALBUM))
        assertEquals(0, libraryTabPageOf(tabs, YTMUSIC))
    }

    @Test
    fun `storage keys are unique so saved orders cannot collide`() {
        val keys = LibraryTab.entries.map { it.storageKey }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun `remote catalogue tabs are refreshable including the Netease album sub tab`() {
        listOf(BILI, YTMUSIC, NETEASE, NETEASEALBUM).forEach { tab ->
            assertTrue("$tab should be refreshable", tab.isRefreshable())
        }
    }

    @Test
    fun `local tabs and a missing tab are not refreshable`() {
        listOf(LOCAL, FAVORITE, QQMUSIC, MY_MUSIC, null).forEach { tab ->
            assertFalse("$tab should not be refreshable", tab.isRefreshable())
        }
    }
}
