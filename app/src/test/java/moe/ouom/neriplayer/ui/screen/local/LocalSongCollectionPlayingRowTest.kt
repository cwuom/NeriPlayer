package moe.ouom.neriplayer.ui.screen.local

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.playback.SongIdentityLookup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class LocalSongCollectionPlayingRowTest {
    @get:Rule val composeRule = createComposeRule()

    private fun song(id: Long) = SongItem(
        id, "Track $id", "Artist", "Album", 0L, 1_000L, null,
        mediaUri = "/m/$id.mp3", localFilePath = "/m/$id.mp3"
    )

    private val one = song(1)
    private val two = song(2)
    private val three = song(3)
    private val nested = song(4)

    private fun page(songs: List<SongItem>) = LocalSongCollection(
        key = "folder", coverKey = "folder", coverSongs = songs, title = "", subtitle = "", metaItems = emptyList(),
        songs = songs + nested, searchPlaceholder = "", emptyText = "",
        breadcrumb = listOf(LocalFolderCrumb("/", "Root"), LocalFolderCrumb("/m", "Music")),
        entries = listOf(LocalCollectionEntry.Section("songs", "Songs")) +
            songs.mapIndexed { index, song -> LocalCollectionEntry.Song(song, index + 1) }
    )

    @Test
    fun `dragging follows local playback aliases without scanning the queue again`() {
        val alias = three.copy(id = 99L, mediaUri = "file:///m/3.mp3", localFilePath = null)
        assertNotEquals(three.stableKey(), alias.stableKey())
        val lookup = Mockito.spy(SongIdentityLookup.forSong(alias))
        var source by mutableStateOf(page(listOf(one, two, three)))
        var shown by mutableStateOf(source)
        var row = -1
        composeRule.setContent { row = rememberLocalCollectionPlayingRow(source, shown, lookup, null) }
        composeRule.runOnIdle {
            assertEquals(4, row)
            shown = source.reordered(listOf(one, three, two).map { it.stableKey() })
        }
        composeRule.runOnIdle {
            assertEquals(3, row)
            shown = source.reordered(listOf(three, one, two).map { it.stableKey() })
        }
        composeRule.runOnIdle {
            assertEquals(2, row)
            Mockito.verify(lookup, Mockito.times(1)).contains(one)
            Mockito.verify(lookup, Mockito.times(1)).contains(three)
            source = page(listOf(one, two))
            shown = source
        }
        composeRule.runOnIdle { assertEquals(-1, row) }
    }

    @Test
    fun `location uses the earliest matching alias in the shown order or the search results`() {
        val source = page(listOf(one, two, three))
        var shown by mutableStateOf(source)
        var current by mutableStateOf(SongIdentityLookup.forSong(three.copy(localFilePath = one.localFilePath)))
        var results by mutableStateOf<List<SongItem>?>(null)
        var row = -1
        composeRule.setContent { row = rememberLocalCollectionPlayingRow(source, shown, current, results) }
        composeRule.runOnIdle {
            assertEquals(2, row)
            shown = source.reordered(listOf(two, three, one).map { it.stableKey() })
        }
        composeRule.runOnIdle {
            assertEquals(3, row)
            current = SongIdentityLookup.forSong(nested)
        }
        composeRule.runOnIdle {
            assertEquals(-1, row)
            results = listOf(two, nested)
        }
        composeRule.runOnIdle {
            assertEquals(1, row)
            results = listOf(one)
        }
        composeRule.runOnIdle { assertEquals(-1, row) }
    }
}
