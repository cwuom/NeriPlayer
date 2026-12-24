package moe.ouom.neriplayer.ui.component.playlist

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.core.mod.ModPlaylistKeeper
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.audio.ModPlaylistEdits
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w412dp-h900dp")
class PlaylistChoiceTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val song = song(1L)
    private val playlists = listOf(
        LocalPlaylist(1L, "Commute", mutableListOf(song(2L), song(1L))),
        LocalPlaylist(2L, "Empty"),
        LocalPlaylist(LocalFilesPlaylist.SYSTEM_ID, LocalFilesPlaylist.currentName(context), mutableListOf(song(1L)))
    )

    private fun song(id: Long) = SongItem(id, "Song $id", "Artist", "Album", 1L, 1_000L, null)

    @Test
    fun `playlists that hold the song are found without a current song too`() {
        assertEquals(setOf(1L, LocalFilesPlaylist.SYSTEM_ID), playlistsContaining(song, playlists))
        assertEquals(emptySet<Long>(), playlistsContaining(song(9L), playlists))
        assertEquals(emptySet<Long>(), playlistsContaining(null, playlists))
    }

    @Test
    fun `the picker names the song and leaves out the scanned local files`() {
        val picked = mutableListOf<Long>()
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "885522", uiStyle = UiStyle.Clean, animateColors = false) {
                AddToPlaylistContent(song, playlists) { picked += it.id }
            }
        }
        val added = context.getString(CoreCommonR.string.playlist_song_already_added)
        rule.waitUntil(5_000L) {
            rule.onAllNodesWithContentDescription(added, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onAllNodesWithContentDescription(added, useUnmergedTree = true).assertCountEquals(1)
        rule.onNodeWithText("Song 1 · Artist").assertExists()
        rule.onNodeWithText(LocalFilesPlaylist.currentName(context)).assertDoesNotExist()
        rule.onNodeWithText("Empty").performClick()
        rule.runOnIdle { assertEquals(listOf(2L), picked) }
    }

    private val installed = MutableStateFlow(listOf(sourceMod("a.b", "Demo music")))
    private val manager = mock(ModManager::class.java).also { `when`(it.mods).thenReturn(installed) }
    private val edits = mock(ModPlaylistEdits::class.java, Answer { it.method.name == "canCreate" })
    private var answer: () -> List<ModPlaylist> = { listOf(ModPlaylist("a.b", "7", "Mine", songCount = 3), ModPlaylist("a.b", "8", "Untold")) }
    private var asked = 0
    private val keeper = mock(ModPlaylistKeeper::class.java, Answer { call ->
        when (call.method.name) {
            "getEdits" -> edits
            "open" -> answer().also { asked++ }
            "add", "addToNew" -> "${call.method.name} ${(call.arguments[0] as? ModPlaylist)?.title ?: call.arguments[0]}"
            else -> null
        }
    })
    private val done = mutableListOf<String?>()
    private val mods = mock(AppMods::class.java, Answer { call ->
        when {
            call.method.name == "getManager" -> manager
            call.method.name.startsWith("getPlaylists") -> keeper
            call.method.name.startsWith("editPlaylists") -> {
                @Suppress("UNCHECKED_CAST")
                done += runBlocking { (call.arguments[1] as suspend ModPlaylistKeeper.() -> String?)(keeper) }
                null
            }
            else -> null
        }
    })

    private fun sourceMod(id: String, name: String) = InstalledMod(
        ModManifest(id, ModKind.Neri, name, permissions = listOf("source")), "", enabled = true, grants = setOf("source"),
        contributions = ModContributions(source = ModSourceSpec(name, methods = listOf("playlists", "add", "create")))
    )

    private fun showWithMods(style: UiStyle, current: SongItem? = song) = rule.setContent {
        NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false, seedColorHex = "885522", uiStyle = style, animateColors = false) {
            CompositionLocalProvider(LocalSongMenuMods provides mods) { AddToPlaylistContent(current, playlists, { done += "closed" }) {} }
        }
    }

    @Test
    fun `a source of a mod has a group of its own that is read when it is opened`() {
        showWithMods(UiStyle.Clean)
        rule.onNodeWithText("Commute").assertExists()
        rule.runOnIdle { assertEquals("nothing is asked for until then", 0, asked) }
        rule.onNodeWithText("Demo music").performClick()
        rule.onNodeWithText("Commute").assertDoesNotExist()
        rule.onNodeWithText("Untold").assertExists()
        rule.onNodeWithText("Mine").performClick()
        rule.onNodeWithText(context.getString(CoreCommonR.string.playlist_create)).performClick()
        rule.runOnIdle { assertEquals(listOf("closed", "add Mine", "closed", "addToNew a.b"), done) }
        rule.onNodeWithText(context.getString(CoreCommonR.string.server_playlist_local_section)).performClick()
        rule.onNodeWithText("Commute").assertExists()
    }

    @Test
    fun `playlists that cannot be read are asked for again`() {
        installed.value = List(4) { sourceMod("a.b$it", "Demo $it") }
        answer = { throw IOException("offline") }
        showWithMods(UiStyle.Material)
        rule.onNodeWithText("Demo 1").performClick()
        rule.onNodeWithText("offline", substring = true).assertExists()
        answer = { emptyList() }
        rule.onNodeWithText(context.getString(CoreCommonR.string.action_retry)).performClick()
        rule.onNodeWithText(context.getString(CoreCommonR.string.mod_browse_empty)).assertExists()
        installed.value = emptyList()
        rule.onNodeWithText("Commute").assertExists()
    }

    @Test
    fun `without a song there is nothing to add to a source`() {
        showWithMods(UiStyle.Clean, current = null)
        rule.onNodeWithText("Demo music").assertDoesNotExist()
    }
}
