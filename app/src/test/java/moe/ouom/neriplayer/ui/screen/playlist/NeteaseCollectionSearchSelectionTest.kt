package moe.ouom.neriplayer.ui.screen.playlist

import android.app.Application
import android.view.View
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.collection.NeteaseCollectionDetailUiState
import moe.ouom.neriplayer.data.model.netease.collection.NeteaseCollectionHeader
import moe.ouom.neriplayer.ui.pictures.PagePictures
import moe.ouom.neriplayer.ui.screen.tab.home.PlaylistHostTestApplication
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = PlaylistHostTestApplication::class, qualifiers = "w430dp-h920dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NeteaseCollectionSearchSelectionTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var window: View
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val originalProcessName = application.applicationInfo.processName
    private val tracks = listOf("Alpha one", "Beta", "Alpha two").mapIndexed { index, name ->
        SongItem(index + 1L, name, "Artist", "Netease Album", 0L, 200_000L, null)
    }

    @Before
    fun setUp() {
        application.applicationInfo.processName = Application.getProcessName()
        if (!AppContainer.isInitialized()) AppContainer.initialize(application)
    }

    @After
    fun restoreProcessName() {
        application.applicationInfo.processName = originalProcessName
    }

    private fun showPlaylist() {
        val state = NeteaseCollectionDetailUiState(
            loading = false, header = NeteaseCollectionHeader(11L, false, "Playlist", "", 0L, 3), tracks = tracks
        )
        compose.setContent {
            window = LocalView.current.rootView
            MaterialTheme { DetailScreen(loaded = state, playlistId = 11L, playlistSource = "netease", onRetry = {}) }
        }
    }

    @Test
    fun `cloud playlist has no song completion in the toolbar or selection menu`() {
        showPlaylist()
        compose.onNodeWithText("Alpha one").assertExists()
        compose.runOnIdle { PagePictures.save("playlist-netease", window) }
        compose.onNodeWithContentDescription(string(AppR.string.song_completion_title)).assertDoesNotExist()

        compose.onNodeWithText("Alpha one").performTouchInput { longClick() }
        count(1).assertExists()
        compose.onNodeWithContentDescription(string(CoreCommonR.string.cd_more_actions)).assertDoesNotExist()
    }

    @Test
    fun `select all during a search leaves the songs the search hides alone`() {
        showPlaylist()
        compose.onNodeWithContentDescription(string(CoreCommonR.string.cd_search_songs)).performClick()
        compose.onAllNodes(hasSetTextAction()).onLast().performTextReplacement("Alpha")
        compose.waitUntil(5_000L) { !isShown("Beta") && isShown("Alpha one") }

        compose.onNodeWithText("Alpha one").performTouchInput { longClick() }
        count(1).assertExists()
        compose.onNodeWithContentDescription(string(CoreCommonR.string.action_select_all)).performClick()
        count(2).assertExists()

        compose.onNodeWithContentDescription(string(CoreCommonR.string.action_deselect_all)).performClick()
        count(0).assertExists()
    }

    private fun isShown(name: String) = compose.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty()
    private fun string(id: Int) = application.getString(id)
    private fun count(size: Int) =
        compose.onNodeWithText(application.resources.getQuantityString(AppR.plurals.common_selected_count, size, size))
}
