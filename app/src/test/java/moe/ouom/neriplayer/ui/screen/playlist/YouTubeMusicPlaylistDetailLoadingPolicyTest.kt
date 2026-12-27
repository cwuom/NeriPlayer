package moe.ouom.neriplayer.ui.screen.playlist

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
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
class YouTubeMusicPlaylistExportTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `a pending export closes when the selected video is hidden or removed`() {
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
            val export = compose.onNodeWithContentDescription(application.getString(CoreCommonR.string.cd_export_playlist))
            val name = "YouTube export"
            val create = compose.onNodeWithText(application.getString(CoreCommonR.string.playlist_create_and_export))
            val confirm = compose.onNodeWithText(application.getString(CoreCommonR.string.playlist_batch_export_confirm_title))
            fun requestExport() {
                export.performClick()
                compose.onAllNodes(hasSetTextAction()).onLast().performTextReplacement(name)
                create.performClick()
                confirm.assertExists()
            }

            // 内容过滤后收藏快照仍含原曲，只有可导出的列表变了
            requestExport()
            compose.runOnIdle { published.value = published.value.copy(tracks = listOf(other)) }
            confirm.assertDoesNotExist()
            create.assertDoesNotExist()
            compose.runOnIdle { published.value = published.value.copy(tracks = tracks) }
            create.assertDoesNotExist()

            requestExport()
            compose.runOnIdle {
                published.value = published.value.copy(
                    tracks = listOf(other), favoriteSnapshot = YouTubeMusicFavoriteSnapshot(listOf(other), 1)
                )
            }
            confirm.assertDoesNotExist()
            create.assertDoesNotExist()
            export.assertIsNotEnabled()
            assertFalse(LocalPlaylistRepository.getInstance(application).playlists.value.any { it.name == name })
        } finally {
            application.applicationInfo.processName = processName
        }
    }
}
