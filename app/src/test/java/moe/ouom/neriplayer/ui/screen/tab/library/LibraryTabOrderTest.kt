package moe.ouom.neriplayer.ui.screen.tab.library

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.BILI
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.FAVORITE
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.LOCAL
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.MY_MUSIC
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.NETEASE
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.NETEASEALBUM
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.PODCAST
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.QQMUSIC
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.ROAMING
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.YTMUSIC
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryTabOrderTest {

    @Test
    fun `international users see YouTube Music before Netease`() {
        assertEquals(
            listOf(LOCAL, FAVORITE, ROAMING, YTMUSIC, NETEASE, PODCAST, BILI, MY_MUSIC),
            libraryTabDisplayOrder(isInternational = true, youtubeEnabled = true)
        )
    }

    @Test
    fun `domestic users see Netease before YouTube Music`() {
        assertEquals(
            listOf(LOCAL, FAVORITE, ROAMING, NETEASE, PODCAST, YTMUSIC, BILI, MY_MUSIC),
            libraryTabDisplayOrder(isInternational = false, youtubeEnabled = true)
        )
    }

    @Test
    fun `disabled YouTube removes its tab for every region`() {
        val expected = listOf(LOCAL, FAVORITE, ROAMING, NETEASE, PODCAST, BILI, MY_MUSIC)

        assertEquals(expected, libraryTabDisplayOrder(isInternational = true, youtubeEnabled = false))
        assertEquals(expected, libraryTabDisplayOrder(isInternational = false, youtubeEnabled = false))
    }

    @Test
    fun `saved order goes first and tabs it does not know keep their default order`() {
        assertEquals(
            listOf(FAVORITE, ROAMING, BILI, LOCAL, NETEASE, PODCAST, YTMUSIC, MY_MUSIC),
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
            listOf(BILI, LOCAL, FAVORITE, ROAMING, NETEASE, PODCAST, MY_MUSIC),
            libraryTabDisplayOrder(
                isInternational = true,
                youtubeEnabled = false,
                customOrder = listOf("bilibili", "youtube_music")
            )
        )
    }

    @Test
    fun `every mod adds a tab at the end that can be moved like the others`() {
        val mods = listOf(LibraryTab.Mod("test.a"), LibraryTab.Mod("test.b"))
        assertEquals(mods, libraryTabDisplayOrder(isInternational = false, modTabs = listOf("test.a", "test.b")).takeLast(2))
        assertEquals(
            listOf(mods[1], LOCAL),
            libraryTabDisplayOrder(
                isInternational = false, customOrder = listOf("mod:test.b", "local", "mod:test.a"), modTabs = listOf("test.a", "test.b")
            ).take(2)
        )
        assertFalse(libraryTabDisplayOrder(isInternational = false, customOrder = listOf("mods", "mod:gone")).any { it is LibraryTab.Mod })
    }

    @Test
    fun `the shared tab of earlier versions turns into one tab per mod in the same place`() {
        val saved = listOf("local", "mods", "favorite", "netease", "youtube_music", "bilibili", "my_music")
        assertEquals(
            listOf(LOCAL, LibraryTab.Mod("test.a"), LibraryTab.Mod("test.b"), FAVORITE),
            libraryTabDisplayOrder(isInternational = false, customOrder = saved, modTabs = listOf("test.a", "test.b")).take(4)
        )
    }

    @Test
    fun `the chosen tab survives the screen being rebuilt`() {
        for (tab in LibraryTab.entries + LibraryTab.Mod("test.a")) assertEquals(tab, LibraryTab.of(tab.storageKey))
        assertNull(LibraryTab.of(""))
        assertNull(LibraryTab.of("mods"))
    }

    @Test
    fun `reordering with YouTube disabled keeps its saved slot`() {
        val saved = listOf("youtube_music", "local", "favorite", "netease", "podcast", "bilibili", "my_music")
        val visible = libraryTabDisplayOrder(isInternational = false, youtubeEnabled = false, customOrder = saved)

        val reordered = libraryTabOrderAfterReorder(
            isInternational = false,
            customOrder = saved,
            reorderedVisibleTabs = listOf(FAVORITE) + (visible - FAVORITE)
        )

        assertEquals(listOf("youtube_music", "favorite", "local", "roaming", "netease", "podcast", "bilibili", "my_music", "mods"), reordered)
    }

    @Test
    fun `an order saved before roaming existed shows it next to the favorites`() {
        val saved = listOf("bilibili", "favorite", "local", "netease", "podcast", "youtube_music", "my_music")
        val shown = libraryTabDisplayOrder(isInternational = false, customOrder = saved)
        assertEquals(listOf(BILI, FAVORITE, ROAMING, LOCAL, NETEASE, PODCAST, YTMUSIC, MY_MUSIC), shown)

        // 用户自己挪过以后就按用户的来
        val moved = libraryTabOrderAfterReorder(isInternational = false, customOrder = saved, reorderedVisibleTabs = shown - ROAMING + ROAMING)
        assertEquals(ROAMING, libraryTabDisplayOrder(isInternational = false, customOrder = moved.orEmpty()).last())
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
        listOf(LOCAL, FAVORITE, ROAMING, QQMUSIC, MY_MUSIC, null).forEach { tab ->
            assertFalse("$tab should not be refreshable", tab.isRefreshable())
        }
    }

    @Test
    fun `international users only see Chinese platforms they signed in to`() {
        val signedOut = setOf(NETEASE, PODCAST, BILI)

        assertEquals(
            listOf(LOCAL, FAVORITE, ROAMING, YTMUSIC, MY_MUSIC),
            libraryTabDisplayOrder(isInternational = true, signedOutTabs = signedOut)
        )
        assertEquals(
            listOf(LOCAL, FAVORITE, ROAMING, YTMUSIC, NETEASE, PODCAST, MY_MUSIC),
            libraryTabDisplayOrder(isInternational = true, signedOutTabs = setOf(BILI))
        )
        assertEquals(
            listOf(LOCAL, FAVORITE, ROAMING, NETEASE, PODCAST, YTMUSIC, BILI, MY_MUSIC),
            libraryTabDisplayOrder(isInternational = false, signedOutTabs = signedOut)
        )
    }

    @Test
    fun `reordering keeps the place of platforms hidden while signed out`() {
        val visible = libraryTabDisplayOrder(isInternational = true, signedOutTabs = setOf(NETEASE, PODCAST, BILI))
        val saved = libraryTabOrderAfterReorder(
            isInternational = true,
            customOrder = emptyList(),
            reorderedVisibleTabs = visible.reversed()
        )

        val signedIn = libraryTabDisplayOrder(isInternational = true, customOrder = saved.orEmpty())
        assertEquals(listOf(MY_MUSIC, YTMUSIC, ROAMING, FAVORITE, NETEASE, PODCAST, BILI, LOCAL), signedIn)
    }

    @Test
    fun `signing in brings the platform tab back`() = runTest {
        val netease = MutableStateFlow(emptyMap<String, String>())
        val states = mutableListOf<Set<LibraryTab>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            signedOutLibraryTabs(netease, MutableStateFlow(emptyMap())).toList(states)
        }

        // 只剩设备信息的 Cookie 不算登录
        netease.value = mapOf("deviceId" to "x")
        netease.value = mapOf("MUSIC_U" to "x")

        assertEquals(listOf(setOf(NETEASE, PODCAST, BILI), setOf(BILI)), states)
    }

    @Test
    fun `disabled podcast hides its tab while keeping the saved slot`() {
        assertEquals(
            listOf(LOCAL, FAVORITE, ROAMING, NETEASE, YTMUSIC, BILI, MY_MUSIC),
            libraryTabDisplayOrder(isInternational = false, youtubeEnabled = true, podcastEnabled = false)
        )
        assertEquals(
            listOf(LOCAL, FAVORITE, ROAMING, YTMUSIC, NETEASE, BILI, MY_MUSIC),
            libraryTabDisplayOrder(isInternational = true, youtubeEnabled = true, podcastEnabled = false)
        )

        val saved = listOf("local", "favorite", "netease", "podcast", "youtube_music", "bilibili", "my_music")
        val visible = libraryTabDisplayOrder(
            isInternational = false, youtubeEnabled = true, customOrder = saved, podcastEnabled = false
        )
        assertEquals(listOf(LOCAL, FAVORITE, ROAMING, NETEASE, YTMUSIC, BILI, MY_MUSIC), visible)

        val reordered = libraryTabOrderAfterReorder(
            isInternational = false,
            customOrder = saved,
            reorderedVisibleTabs = visible.reversed()
        )
        assertEquals(
            listOf("my_music", "bilibili", "youtube_music", "netease", "podcast", "roaming", "favorite", "local", "mods"),
            reordered
        )
    }

    @Test
    fun `local music only keeps the tabs that do not belong to a platform`() {
        for (international in listOf(false, true)) {
            assertEquals(
                listOf(LibraryTab.LOCAL, LibraryTab.FAVORITE, LibraryTab.ROAMING, LibraryTab.MY_MUSIC, LibraryTab.Mod("lab")),
                libraryTabDisplayOrder(
                    isInternational = international, youtubeEnabled = false, modTabs = listOf("lab"), localOnly = true
                )
            )
        }
    }
}
