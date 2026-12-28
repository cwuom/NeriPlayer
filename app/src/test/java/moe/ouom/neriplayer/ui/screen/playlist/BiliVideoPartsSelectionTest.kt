package moe.ouom.neriplayer.ui.screen.playlist

import android.app.Application
import androidx.activity.ComponentDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.playlist.selection.SELECTION_TRAY_TAG
import moe.ouom.neriplayer.ui.component.playlist.selection.SelectionTools
import moe.ouom.neriplayer.ui.component.overlay.DensityScaledModalBottomSheet
import moe.ouom.neriplayer.ui.feedback.AppFeedbackRule
import moe.ouom.neriplayer.ui.feedback.latestToast
import moe.ouom.neriplayer.ui.screen.tab.settings.SettingsAppRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** 分 P 面板里选歌单时，歌单面板盖在它上面，勾选的分 P 要等真的加进去了才放掉 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h1200dp")
class BiliVideoPartsSelectionTest {
    private val rule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(SettingsAppRule()).around(AppFeedbackRule()).around(rule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val parts = List(2) { SongItem(8_410_001L + it, "Part $it", "Uploader", "Bilibili", 1L, 200_000L, null) }
    private var selecting by mutableStateOf(true)

    @OptIn(ExperimentalMaterial3Api::class)
    @Before
    fun openParts() {
        runBlocking { assertTrue(LocalPlaylistRepository.getInstance(context).awaitInitialized()) }
        rule.setContent {
            MaterialTheme {
                DensityScaledModalBottomSheet(
                    onDismissRequest = {}, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), sheetGesturesEnabled = false
                ) {
                    BiliVideoPartsSelection(selecting, songs = { parts }, onDone = { selecting = false }, tools = SelectionTools()) {
                        Text("Two parts")
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun `closing the playlist sheet leads back to the chosen parts`() {
        choosePlaylist()

        rule.runOnUiThread { (ShadowDialog.getLatestDialog() as ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()

        rule.onNode(hasSetTextAction()).assertDoesNotExist()
        partsAreStillChosen()
    }

    @Test
    fun `parts that could not be added stay chosen and the message is above the sheet`() {
        choosePlaylist()
        rule.onNode(hasSetTextAction()).performTextInput("Evening")
        rule.onNodeWithText(text(CoreCommonR.string.playlist_create_and_add)).performClick()
        rule.onNodeWithText(text(CoreCommonR.string.playlist_batch_export_confirm_button)).performClick()

        rule.waitUntil(WAIT_MS) { latestToast() == text(CoreCommonR.string.playlist_export_failed) }
        partsAreStillChosen()
    }

    private fun choosePlaylist() {
        rule.onNodeWithContentDescription(text(CoreCommonR.string.playlist_add_to)).performClick()
        rule.waitForIdle()
        rule.onNode(hasSetTextAction()).assertIsDisplayed()
    }

    private fun partsAreStillChosen() {
        rule.waitForIdle()
        assertEquals(true, selecting)
        rule.onNodeWithText("Two parts").assertIsDisplayed()
        rule.onNodeWithTag(SELECTION_TRAY_TAG).assertIsDisplayed()
    }

    private fun text(resource: Int) = context.getString(resource)

    private companion object {
        const val WAIT_MS = 10_000L
    }
}
