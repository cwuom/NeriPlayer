package moe.ouom.neriplayer.ui.screen.local

import android.app.Application
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.screen.playlist.PlaylistModernPlaybackActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class LocalFolderRemovalDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val events = mutableListOf<String>()

    private fun showDialog() = composeRule.setContent {
        MaterialTheme {
            LocalFolderRemovalDialog(
                path = "/storage/emulated/0/Music/Rock",
                name = "Rock",
                songCount = 2,
                onDismiss = { events += "dismiss" },
                onConfirmed = { events += "close page" },
                removeFolder = { _, path -> events += path }
            )
        }
    }

    @Test
    fun `confirming removes the folder and then closes its page`() {
        showDialog()

        composeRule.onNodeWithText(context.getString(AppR.string.local_library_remove_action)).performClick()

        assertEquals(listOf("/storage/emulated/0/Music/Rock", "dismiss", "close page"), events)
    }

    @Test
    fun `cancelling keeps the folder`() {
        showDialog()

        composeRule.onNodeWithText(context.getString(CoreCommonR.string.action_cancel)).performClick()

        assertEquals(listOf("dismiss"), events)
    }

    @Test
    fun `only folder pages have the removal in the more menu`() {
        composeRule.setContent { MaterialTheme { MoreMenu(onRemoveFromLibrary = { events += "remove" }) } }

        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.playlist_playback_more_options))
            .performClick()
        composeRule.onNodeWithText(context.getString(AppR.string.local_library_remove)).performClick()

        assertEquals(listOf("remove"), events)
    }

    @Test
    fun `other pages do not offer the removal`() {
        composeRule.setContent { MaterialTheme { MoreMenu(onRemoveFromLibrary = null) } }

        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.playlist_playback_more_options))
            .performClick()

        composeRule.onNodeWithText(context.getString(CoreCommonR.string.playlist_export_to_local)).assertExists()
        composeRule.onNodeWithText(context.getString(AppR.string.local_library_remove)).assertDoesNotExist()
        assertTrue(events.isEmpty())
    }

    @Composable
    private fun MoreMenu(onRemoveFromLibrary: (() -> Unit)?) = PlaylistModernPlaybackActions(
        songCount = 2, shuffleEnabled = false, repeatMode = 0,
        onPlayInOrder = {}, onShufflePlay = {}, onToggleShuffle = {}, onCycleRepeatMode = {},
        onExportToLocalPlaylist = {}, onRemoveFromLibrary = onRemoveFromLibrary
    )
}
