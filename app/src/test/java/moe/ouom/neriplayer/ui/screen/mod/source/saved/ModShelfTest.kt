package moe.ouom.neriplayer.ui.screen.mod.source.saved

import androidx.compose.runtime.mutableStateOf
import moe.ouom.neriplayer.data.model.playlist.FavoritePlaylist
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.mod.source.ModTargetKind
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.screen.mod.source.ModSourceEntry
import moe.ouom.neriplayer.ui.screen.tab.library.FavoriteArtistPlatform
import moe.ouom.neriplayer.ui.viewmodel.mod.ModBrowseRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModShelfTest {
    private val full = ModSourceEntry("a.b", "Full", setOf("playlists", "savedAlbums", "savedArtists"))
    private val small = ModSourceEntry("c.d", "Small", setOf("playlists"))
    private val shelf = ModShelf(mutableStateOf(ModTargetKind.Playlist))

    @Test
    fun aSourceOnlyOffersWhatItCanList() {
        assertEquals(listOf(ModTargetKind.Playlist, ModTargetKind.Album, ModTargetKind.Artist), ModShelf.kindsOf(full))
        assertEquals(listOf(ModTargetKind.Playlist), ModShelf.kindsOf(small))
    }

    @Test
    fun anotherSourceFallsBackToItsPlaylists() {
        assertEquals(ModBrowseRequest.Playlists("a.b"), shelf.requestOf(full))
        shelf.select(ModTargetKind.Album)
        assertEquals(ModBrowseRequest.Saved("a.b", ModTargetKind.Album), shelf.requestOf(full))
        assertEquals(ModBrowseRequest.Playlists("c.d"), shelf.requestOf(small))
        assertEquals("coming back shows the albums again", ModTargetKind.Album, shelf.kindOf(full))
    }

    @Test
    fun aSourceWithoutPlaylistsStartsWithWhatItHas() {
        val albums = ModSourceEntry("e.f", "Albums", setOf("savedAlbums", "savedArtists"))
        assertEquals(listOf(ModTargetKind.Album, ModTargetKind.Artist), ModShelf.kindsOf(albums))
        assertEquals(ModBrowseRequest.Saved("e.f", ModTargetKind.Album), shelf.requestOf(albums))
        shelf.select(ModTargetKind.Artist)
        assertEquals(ModBrowseRequest.Saved("e.f", ModTargetKind.Artist), shelf.requestOf(albums))
        assertEquals("nobody asks for playlists it does not have", ModBrowseRequest.Playlists("c.d"), shelf.requestOf(small))
    }

    /** 漫游的入口跟着第一类走，选了别的也不跟过去 */
    @Test
    fun theRadioIsOnTheFirstKindEvenWithoutPlaylists() {
        assertEquals(ModBrowseRequest.Playlists("a.b"), ModShelf.firstOf(full))
        assertEquals(ModBrowseRequest.Saved("e.f", ModTargetKind.Artist), ModShelf.firstOf(ModSourceEntry("e.f", "Artists", setOf("savedArtists", "radio"))))
        val albums = ModSourceEntry("e.f", "Albums", setOf("savedAlbums", "savedArtists", "radio"))
        assertEquals(shelf.requestOf(albums), ModShelf.firstOf(albums))
        shelf.select(ModTargetKind.Artist)
        assertEquals(ModBrowseRequest.Saved("e.f", ModTargetKind.Album), ModShelf.firstOf(albums))
        val radio = ModSourceEntry("g.h", "Radio", setOf("radio"))
        assertNull("nothing is asked of a source that only has a radio", shelf.requestOf(radio))
        assertNull(ModShelf.firstOf(radio))
    }

    @Test
    fun playlistsKeepTheirOrderInsideTheirGroups() {
        fun list(id: String, group: String = "") = ModPlaylist("a.b", id, id, group = group)
        val groups = playlistGroups(listOf(list("1", "运动"), list("2"), list("3", "工作"), list("4", "运动"), list("5")))
        assertEquals(listOf("" to listOf("2", "5"), "运动" to listOf("1", "4"), "工作" to listOf("3")), groups.map { (name, items) -> name to items.map { it.id } })
        assertTrue(playlistGroups(emptyList()).isEmpty())
    }

    @Test
    fun theNameComesFromTheSourceAndThenFromTheMod() {
        val mod = InstalledMod(ModManifest("a.b", ModKind.Neri, "模组"), "")
        assertEquals("模组", modSourceName("a.b", listOf(mod)))
        assertEquals("音源", modSourceName("a.b", listOf(mod.copy(contributions = ModContributions(source = ModSourceSpec("音源"))))))
        assertNull(modSourceName("gone", listOf(mod)))
    }

    @Test
    fun artistsOfModsGetTheirOwnTabOnceThereIsOne() {
        fun artist(source: String) = FavoritePlaylist(1, "a", null, 0, source, songs = emptyList())
        val builtIn = FavoriteArtistPlatform.entries - FavoriteArtistPlatform.MODS
        assertEquals(builtIn, FavoriteArtistPlatform.shown(listOf(artist(FavoriteArtistPlatform.NETEASE.source))))
        assertEquals(FavoriteArtistPlatform.entries.toList(), FavoriteArtistPlatform.shown(listOf(artist("mod-artist:a.b"))))
        assertEquals("the page does not jump away", FavoriteArtistPlatform.entries.toList(), FavoriteArtistPlatform.shown(emptyList(), FavoriteArtistPlatform.MODS))
        assertTrue(FavoriteArtistPlatform.MODS.holds("mod-artist:a.b"))
        assertFalse(FavoriteArtistPlatform.MODS.holds("mod-album:a.b"))
        assertFalse(FavoriteArtistPlatform.NETEASE.holds("mod-artist:a.b"))
        assertEquals(setOf(FavoriteArtistPlatform.NETEASE, FavoriteArtistPlatform.YOUTUBE), FavoriteArtistPlatform.entries.filter { it.canImport }.toSet())
    }
}
