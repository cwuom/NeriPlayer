package moe.ouom.neriplayer.ui.bigscreen.library

import moe.ouom.neriplayer.ui.bigscreen.library.BigLibraryTab.Albums
import moe.ouom.neriplayer.ui.bigscreen.library.BigLibraryTab.Artists
import moe.ouom.neriplayer.ui.bigscreen.library.BigLibraryTab.Bilibili
import moe.ouom.neriplayer.ui.bigscreen.library.BigLibraryTab.Folders
import moe.ouom.neriplayer.ui.bigscreen.library.BigLibraryTab.Netease
import moe.ouom.neriplayer.ui.bigscreen.library.BigLibraryTab.Playlists
import moe.ouom.neriplayer.ui.bigscreen.library.BigLibraryTab.Server
import moe.ouom.neriplayer.ui.bigscreen.library.BigLibraryTab.YouTube
import org.junit.Assert.assertEquals
import org.junit.Test

class BigLibraryTabsTest {
    private val local = listOf(Playlists, Albums, Artists, Folders)

    @Test
    fun `playing only local music keeps the user's own server`() {
        assertEquals(local + Server, bigLibraryTabs(youtubeEnabled = false, serverEnabled = true, international = false, localOnly = true))
        assertEquals(local, bigLibraryTabs(youtubeEnabled = true, serverEnabled = false, international = true, localOnly = true))
    }

    @Test
    fun `the region decides which platform comes first`() {
        assertEquals(local + listOf(Netease, YouTube, Bilibili), bigLibraryTabs(youtubeEnabled = true, serverEnabled = false, international = false, localOnly = false))
        assertEquals(local + listOf(YouTube, Netease, Bilibili), bigLibraryTabs(youtubeEnabled = true, serverEnabled = false, international = true, localOnly = false))
    }
}
