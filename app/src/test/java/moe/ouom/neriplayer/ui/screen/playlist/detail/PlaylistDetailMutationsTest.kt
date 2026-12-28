package moe.ouom.neriplayer.ui.screen.playlist.detail

import android.app.Application
import androidx.compose.material3.SnackbarHostState
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylistSongAddResult
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 选歌的页面靠 onAdded 退出多选，没有写进去就不能调用 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PlaylistDetailMutationsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val songs = listOf(SongItem(1L, "Song", "Artist", "Album", 1L, 1_000L, null))
    private val target = LocalPlaylist(5L, "Evening", songs.toMutableList())
    private val repository = mock(LocalPlaylistRepository::class.java)
    private var added = 0

    @Test
    fun `the page hears about songs that were added`() = runTest {
        doAnswer { target }.`when`(repository).createPlaylistWithSongs("Evening", songs)
        doAnswer { LocalPlaylistSongAddResult(emptyList()) }.`when`(repository).addSongsToPlaylistWithResult(5L, songs)

        backgroundScope.launchExportToNewLocalPlaylist("test", context, SnackbarHostState(), repository, "Evening", songs) { added++ }
        runCurrent()
        assertEquals(1, added)
        backgroundScope.launchExportToLocalPlaylist("test", context, SnackbarHostState(), repository, target, songs) { added++ }
        runCurrent()
        assertEquals("songs that were there already count as well", 2, added)
    }

    @Test
    fun `the page keeps its selection when nothing could be written`() = runTest {
        doAnswer { throw IOException("disk full") }.`when`(repository).createPlaylistWithSongs("Evening", songs)
        doAnswer { throw IOException("disk full") }.`when`(repository).addSongsToPlaylistWithResult(5L, songs)

        backgroundScope.launchExportToNewLocalPlaylist("test", context, SnackbarHostState(), repository, "Evening", songs) { added++ }
        backgroundScope.launchExportToLocalPlaylist("test", context, SnackbarHostState(), repository, target, songs) { added++ }
        runCurrent()

        assertEquals(0, added)
    }
}
