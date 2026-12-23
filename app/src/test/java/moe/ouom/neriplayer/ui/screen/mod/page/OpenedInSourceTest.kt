package moe.ouom.neriplayer.ui.screen.mod.page

import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.LxPlatforms
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.mod.audio.ModArtist
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModExploreSection
import moe.ouom.neriplayer.mod.audio.ModListType
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.mock

/** 页面的地址写进系统保存的状态里，应用被关掉再回来时要能还原成原来那一个 */
class OpenedInSourceTest {
    private val mod = FakeModPages().mod()
    private var installed: InstalledMod? = mod
    private val manager = mock(ModManager::class.java) { call ->
        if (call.method.name == "find") installed else MutableStateFlow(listOfNotNull(installed))
    }
    private val catalog = ModCatalog(manager, mock(LxPlatforms::class.java))

    private fun open(target: ModPageTarget) = openedInSource(ModPageLink("a.b", target), catalog)

    @Test
    fun everyKindComesBackAsItWas() {
        val playlist = ModPlaylist("a.b", "1", "List", description = "Words", songCount = 3, creator = "Me", editable = false)
        val album = ModAlbum("a.b", "2", "Album", artist = "One", songCount = 9, date = "2026")
        val artist = ModArtist("a.b", "3", "One", detail = "Folk")
        val section = ModExploreSection("New", id = "new", type = ModListType.Albums)
        assertEquals(OpenedInSource.Playlist(playlist), open(ModPageTarget(playlist = playlist.link())))
        assertEquals(OpenedInSource.Album(album), open(ModPageTarget(album = album.link())))
        assertEquals(OpenedInSource.Artist(artist), open(ModPageTarget(artist = artist.link())))
        assertEquals(OpenedInSource.Section(section), open(ModPageTarget(section = section.link())))
    }

    /** 从播放队列回来时，要知道地址里的名字是哪一次登录看到的 */
    @Test
    fun aPlaylistRemembersWhoSawIt() {
        val playlist = ModPlaylist("a.b", "1", "List", editable = true)
        val link = ModPageLink("a.b", ModPageTarget(playlist = playlist.link()))
        assertNull(link.seenBy)
        assertEquals(link, link.seenBy(null))
        val again = ModPageLink.decode(link.seenBy("7").encode())!!
        assertEquals("7", again.seenBy)
        assertEquals("the later one counts", "null", again.seenBy("null").seenBy)
        assertEquals(OpenedInSource.Playlist(playlist), open(again.target))
        val report = ModPageLink("a.b", ModPageTarget("report"))
        assertEquals(report, report.seenBy("7"))
    }

    @Test
    fun nothingOpensWithoutTheModOrAnAddress() {
        assertNull(open(ModPageTarget("report")))
        installed = null
        assertNull(open(ModPageTarget(album = ModAlbum("a.b", "2", "Album").link())))
    }
}
