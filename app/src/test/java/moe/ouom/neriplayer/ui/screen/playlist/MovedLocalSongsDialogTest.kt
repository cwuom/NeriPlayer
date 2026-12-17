package moe.ouom.neriplayer.ui.screen.playlist

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.MovedLocalSongsNotice
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class MovedLocalSongsDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val title = context.getString(AppR.string.moved_local_songs_title)

    @Test
    fun `moved songs are explained once`() {
        val notice = MovedLocalSongsNotice(context)
        runBlocking { notice.recordOnFirstRun(repositoryWithSongs(2)) }
        composeRule.setContent { MaterialTheme { MovedLocalSongsDialog(notice) } }

        composeRule.onNodeWithText(title).assertExists()
        composeRule.onNodeWithText(context.resources.getQuantityString(AppR.plurals.moved_local_songs_message, 2, 2))
            .assertExists()
        composeRule.onNodeWithText(context.getString(AppR.string.moved_local_songs_confirm)).performClick()

        composeRule.onNodeWithText(title).assertDoesNotExist()
        assertEquals(0, MovedLocalSongsNotice(context).movedSongCount.value)
    }

    @Test
    fun `nothing is shown when no song was moved`() {
        composeRule.setContent { MaterialTheme { MovedLocalSongsDialog(MovedLocalSongsNotice(context)) } }

        composeRule.onNodeWithText(title).assertDoesNotExist()
    }

    private suspend fun repositoryWithSongs(count: Int): LocalPlaylistRepository {
        val songs = (1L..count).map { id ->
            SongItem(id = id, name = "s$id", artist = "", album = "", albumId = 0L, durationMs = 0L, coverUrl = null)
        }
        val repository = mock(LocalPlaylistRepository::class.java)
        `when`(repository.awaitInitialized()).thenReturn(true)
        `when`(repository.playlists).thenReturn(
            MutableStateFlow(listOf(LocalPlaylist(LocalFilesPlaylist.SYSTEM_ID, "Local Files", songs.toMutableList())))
        )
        return repository
    }
}
