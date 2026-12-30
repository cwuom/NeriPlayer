package moe.ouom.neriplayer.ui.viewmodel.playlist

import android.app.Application
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.local.refresh.LocalLibraryAutoRefresh
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

@OptIn(ExperimentalCoroutinesApi::class)
class LocalPlaylistDetailLibraryRefreshTest {
    private val libraryRefresh = mock(LocalLibraryAutoRefresh::class.java)

    @Test
    fun `every visit to local files asks for a refresh`() = runTest {
        visitPlaylists(LocalFilesPlaylist.SYSTEM_ID, LocalFilesPlaylist.SYSTEM_ID)

        verify(libraryRefresh, times(2)).requestRefresh()
    }

    @Test
    fun `other playlists do not refresh the library`() = runTest {
        visitPlaylists(2L)

        verify(libraryRefresh, never()).requestRefresh()
    }

    private suspend fun TestScope.visitPlaylists(vararg ids: Long) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val playlists = ids.distinct().map { LocalPlaylist(id = it, name = "playlist $it") }
        val repository = mock(LocalPlaylistRepository::class.java)
        `when`(repository.playlists).thenReturn(MutableStateFlow(playlists))
        `when`(repository.initializationReadyFlow).thenReturn(MutableStateFlow(true))
        `when`(repository.awaitInitialized()).thenReturn(true)
        val viewModel = LocalPlaylistDetailViewModel(mock(Application::class.java), { libraryRefresh }) { repository }
        try {
            ids.forEach { id ->
                viewModel.start(id)
                testScheduler.runCurrent()
            }
        } finally {
            viewModel.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }
}
