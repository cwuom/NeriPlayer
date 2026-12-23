package moe.ouom.neriplayer.ui.component.playlist

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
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
}
