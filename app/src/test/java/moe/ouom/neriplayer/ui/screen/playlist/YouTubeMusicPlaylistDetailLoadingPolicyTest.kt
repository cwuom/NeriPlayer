package moe.ouom.neriplayer.ui.screen.playlist

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.screen.tab.home.PlaylistHostTestApplication
import moe.ouom.neriplayer.ui.viewmodel.playlist.YouTubeMusicFavoriteSnapshot
import moe.ouom.neriplayer.ui.viewmodel.playlist.YouTubeMusicPlaylistDetailUiState
import moe.ouom.neriplayer.ui.viewmodel.playlist.YouTubeMusicPlaylistDetailViewModel
import moe.ouom.neriplayer.ui.viewmodel.playlist.shouldMarkYouTubeMusicPlaylistTracksUnavailable
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

class YouTubeMusicPlaylistDetailLoadingPolicyTest {

    @Test
    fun showsLoading_whenRequestedPlaylistHasNoPublishedState() {
        assertTrue(
            shouldShowYouTubeMusicPlaylistDetailLoading(
                requestedBrowseId = "VLrequested",
                loadedBrowseId = null,
                loading = false
            )
        )
    }

    @Test
    fun showsLoading_whenPublishedStateBelongsToAnotherPlaylist() {
        assertTrue(
            shouldShowYouTubeMusicPlaylistDetailLoading(
                requestedBrowseId = "VLrequested",
                loadedBrowseId = "VLprevious",
                loading = false
            )
        )
    }

    @Test
    fun hidesLoading_whenRequestedPlaylistIsFullyPublished() {
        assertFalse(
            shouldShowYouTubeMusicPlaylistDetailLoading(
                requestedBrowseId = "VLrequested",
                loadedBrowseId = "VLrequested",
                loading = false
            )
        )
    }

    @Test
    fun marksTracksUnavailable_onlyWhenRemotePlaylistClaimsTracksButParsesNone() {
        assertTrue(
            shouldMarkYouTubeMusicPlaylistTracksUnavailable(
                declaredTrackCount = 1,
                hasUsableTracks = false
            )
        )
        assertFalse(
            shouldMarkYouTubeMusicPlaylistTracksUnavailable(
                declaredTrackCount = 0,
                hasUsableTracks = false
            )
        )
        assertFalse(
            shouldMarkYouTubeMusicPlaylistTracksUnavailable(
                declaredTrackCount = 1,
                hasUsableTracks = true
            )
        )
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = PlaylistHostTestApplication::class, qualifiers = "w430dp-h920dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class YouTubeMusicPlaylistSelectionTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `a hidden video stays selected and a removed one does not`() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val processName = application.applicationInfo.processName
        application.applicationInfo.processName = Application.getProcessName()
        try {
            if (!AppContainer.isInitialized()) AppContainer.initialize(application)
            val playlist = YouTubeMusicPlaylist("VL41", "41", "Playlist", "", "", 2)
            val first = SongItem(
                1L, "Alpha", "Artist", "Album", 1L, 100_000L, null,
                channelId = "youtubeMusic", audioId = "alpha"
            )
            val other = first.copy(id = 2, name = "Beta", audioId = "beta")
            val tracks = listOf(first, other)
            val published = MutableStateFlow(YouTubeMusicPlaylistDetailUiState(
                loading = false, playlist = playlist, tracks = tracks, allTracksLoaded = true,
                favoriteSnapshot = YouTubeMusicFavoriteSnapshot(tracks, tracks.size)
            ))
            val vm = mock(YouTubeMusicPlaylistDetailViewModel::class.java)
            `when`(vm.uiState).thenReturn(published)
            val factory = viewModelFactory { initializer { vm } }
            compose.setContent {
                viewModel<YouTubeMusicPlaylistDetailViewModel>(factory = factory)
                MaterialTheme { YouTubeMusicPlaylistDetailScreen(playlist, offlineMode = true) }
            }
            compose.onNodeWithText(first.name).performTouchInput { longClick() }
            fun count(size: Int) = compose.onNodeWithText(
                application.resources.getQuantityString(AppR.plurals.common_selected_count, size, size)
            )
            count(1).assertExists()

            // 内容过滤后收藏快照仍含原曲，只是暂时看不见
            compose.runOnIdle { published.value = published.value.copy(tracks = listOf(other)) }
            count(1).assertExists()

            compose.runOnIdle {
                published.value = published.value.copy(favoriteSnapshot = YouTubeMusicFavoriteSnapshot(listOf(other), 1))
            }
            count(0).assertExists()
            compose.runOnIdle {
                published.value = published.value.copy(tracks = tracks, favoriteSnapshot = YouTubeMusicFavoriteSnapshot(tracks, tracks.size))
            }
            count(0).assertExists()
        } finally {
            application.applicationInfo.processName = processName
        }
    }
}
