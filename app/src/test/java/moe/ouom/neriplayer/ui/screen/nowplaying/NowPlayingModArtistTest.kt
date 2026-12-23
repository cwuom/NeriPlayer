package moe.ouom.neriplayer.ui.screen.nowplaying

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import moe.ouom.neriplayer.core.mod.AppModScreen
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.modSongLinks
import moe.ouom.neriplayer.core.mod.openAlbum
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModArtistLink
import moe.ouom.neriplayer.data.model.extension.ModSongInfo
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.dialog.ModDialog
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock

/** 播放页点歌手，模组的歌打开模组自己的歌手页 */
class NowPlayingModArtistTest {
    private val mod = InstalledMod(
        ModManifestParser.parse("/**\n * @neri 1\n * @id a.b\n * @name Demo\n * @permission source\n */"), sha256 = "", enabled = true,
        grants = setOf("source"), contributions = ModContributions(source = ModSourceSpec("Demo", methods = listOf("artist", "album")))
    )
    private val opened = mutableListOf<ModPageTarget>()
    private val asked = mutableListOf<List<String>>()
    private var choice: JsonElement? = null
    private val manager = mock(ModManager::class.java) { call ->
        if (call.method.name == "getMods") MutableStateFlow(listOf(mod)) else mod
    }
    private val screen = mock(AppModScreen::class.java) { call ->
        if (call.method.name == "string") "Choose" else choice.also { asked += call.getArgument<ModDialog>(1).items.map { it.title } }
    }
    private val mods = mock(AppMods::class.java) { call ->
        when (call.method.name.substringBefore('$')) {
            "getScreen" -> screen
            "getManager" -> manager
            "openPage" -> opened.add(call.getArgument(1)).let { null }
            else -> CompletableDeferred(Unit).also { runBlocking { call.getArgument<suspend () -> Unit>(2)() } }
        }
    }

    private fun song(vararg artists: String, albumId: String? = null) = SongItem(
        1L, "Song", artists.joinToString(" / "), "Album", 0L, 0L, null, channelId = ModSongRef.CHANNEL, audioId = ModSongRef("a.b", "s1").audioId,
        modInfo = ModSongInfo(artists = artists.map { ModArtistLink("id-$it", it) }, albumId = albumId)
    )

    private fun openedArtists() = opened.map { (it.artist?.get("name") as? JsonPrimitive)?.contentOrNull }

    @Test
    fun oneArtistOpensRightAway() {
        assertTrue(openModArtist(song("One"), mods))
        assertEquals(listOf("One"), openedArtists())
        assertTrue(asked.isEmpty())
    }

    @Test
    fun severalArtistsAreOfferedFirst() {
        choice = JsonPrimitive(1)
        assertTrue(openModArtist(song("One", "Two"), mods))
        assertEquals(listOf(listOf("One", "Two")), asked)
        assertEquals(listOf("Two"), openedArtists())
        choice = null
        assertTrue("closing the question opens nothing", openModArtist(song("One", "Two"), mods))
        assertEquals(1, opened.size)
    }

    @Test
    fun songsWithoutAnArtistPageGoOnToTheNativeOnes() {
        assertFalse(openModArtist(song(albumId = "9"), mods))
        assertFalse(openModArtist(song("One").copy(modInfo = null), mods))
        assertTrue(opened.isEmpty())
    }

    @Test
    fun theAlbumOpensWithWhatTheSongKnows() {
        mods.openAlbum(modSongLinks(listOf(mod), song(albumId = "9"))!!)
        assertEquals("Album", (opened.single().album?.get("title") as JsonPrimitive).contentOrNull)
        mods.openAlbum(modSongLinks(listOf(mod), song("One"))!!)
        assertEquals(1, opened.size)
    }
}
