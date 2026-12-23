package moe.ouom.neriplayer.core.mod

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModArtistLink
import moe.ouom.neriplayer.data.model.extension.ModSongInfo
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModSongLinksTest {
    private fun mod(vararg methods: String) = InstalledMod(
        ModManifestParser.parse("/**\n * @neri 1\n * @id a.b\n * @name Demo\n * @permission source\n */"), sha256 = "", enabled = true,
        grants = setOf("source"), contributions = ModContributions(source = ModSourceSpec("Demo", methods = methods.toList()))
    )

    private val info = ModSongInfo(artists = listOf(ModArtistLink("1", "One"), ModArtistLink("2", "Two")), albumId = "9")
    private val song = SongItem(
        1L, "Song", "One / Two", "Album", 0L, 0L, "https://x/c.jpg", channelId = ModSongRef.CHANNEL, audioId = ModSongRef("a.b", "s1").audioId, modInfo = info
    )

    @Test
    fun aSongLeadsToItsArtistsAndAlbum() {
        val links = modSongLinks(listOf(mod("artist", "album")), song)!!
        assertEquals(listOf("One", "Two"), links.artists.map { it.name })
        assertEquals("9" to "Album", links.album?.let { it.id to it.title })
    }

    @Test
    fun onlyPagesTheModCanShowAreOffered() {
        assertNull(modSongLinks(listOf(mod("artist")), song)!!.album)
        assertEquals(emptyList<ModArtistLink>(), modSongLinks(listOf(mod("album")), song)!!.artists)
        assertNull(modSongLinks(listOf(mod("search")), song))
        assertNull("the mod is off", modSongLinks(listOf(mod("artist", "album").copy(enabled = false)), song))
        assertNull("another platform", modSongLinks(listOf(mod("artist")), song.copy(channelId = null, audioId = "s1")))
        assertNull(modSongLinks(listOf(mod("artist")), song.copy(modInfo = null)))
    }
}
