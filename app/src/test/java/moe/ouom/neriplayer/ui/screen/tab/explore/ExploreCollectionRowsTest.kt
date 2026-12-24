package moe.ouom.neriplayer.ui.screen.tab.explore

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.NeteaseSearchArtistResult
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en")
class ExploreCollectionRowsTest {
    @get:Rule
    val rule = createComposeRule()
    private var offline by mutableStateOf(false)
    private val opened = mutableListOf<String>()

    private fun show(rows: @Composable () -> Unit) = rule.setContent { MaterialTheme { Column { rows() } } }

    @Test
    fun anArtistShowsHowMuchThereIs() {
        show { NeteaseArtistSearchRow(NeteaseSearchArtistResult(NeteaseArtistSummary(7, "Artist"), null, 12, 1), offline) { opened += "artist" } }
        rule.onNodeWithText("12 songs · 1 album").assertExists()
        offline = true
        rule.onNodeWithText("Artist").performClick()
        assertEquals(listOf("artist"), opened)
    }

    @Test
    fun albumsAndPlaylistsOfAModShowWhatIsKnown() {
        show {
            ModAlbumRow(ModAlbum("a.b", "1", "Album", artist = "Artist", songCount = 9, date = "2024"), offline) { opened += "album" }
            ModAlbumRow(ModAlbum("a.b", "2", "Bare"), offline) { opened += "bare" }
            ModPlaylistRow(ModPlaylist("a.b", "3", "List", songCount = 1), offline) { opened += "list" }
        }
        rule.onNodeWithText("Artist · 2024 · 9 songs").assertExists()
        rule.onNodeWithText("1 song").assertExists()
        offline = true
        listOf("Album", "Bare", "List").forEach { rule.onNodeWithText(it).performClick() }
        assertEquals(listOf("album", "bare", "list"), opened)
    }
}
