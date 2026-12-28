package moe.ouom.neriplayer.ui.screen.history

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.component.playlist.selection.SELECTION_TRAY_TAG
import moe.ouom.neriplayer.ui.screen.tab.settings.SettingsAppRule
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 从托盘删除选中的播放记录：问过才删，只删选中的 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h1200dp")
class RecentDeleteSelectedTest {
    private val rule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(SettingsAppRule()).around(rule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val songs = List(4) { SongItem(it + 1L, "Song $it", "Artist", "Album", 1L, 1_000L, null) }
    private var plays by mutableStateOf(songs)
    private var selected by mutableStateOf(listOf(songs[0], songs[3]))
    private var selecting by mutableStateOf(true)

    @Before
    fun showSelection() {
        rule.setContent {
            MaterialTheme {
                RecentSelectionTray(selecting, { selected }, onDone = { selecting = false }, onDelete = { plays = plays - it.toSet() }) {
                    Text("${plays.size} plays")
                }
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun `only the chosen plays go, and only after the answer`() {
        askToDelete()
        rule.runOnIdle { assertEquals("the question is still open", songs to true, plays to selecting) }

        rule.onNodeWithText(context.getString(CoreCommonR.string.action_delete)).performClick()

        rule.runOnIdle { assertEquals(listOf(songs[1], songs[2]) to false, plays to selecting) }
        rule.onNodeWithText("2 plays").assertIsDisplayed()
    }

    @Test
    fun `a cancel keeps the plays and the selection`() {
        askToDelete()
        rule.onNodeWithText(context.getString(CoreCommonR.string.action_cancel)).performClick()

        rule.runOnIdle { assertEquals(songs to true, plays to selecting) }
        rule.onNodeWithTag(SELECTION_TRAY_TAG).assertIsDisplayed()
    }

    @Test
    fun `the plays that were asked about are the ones that go`() {
        askToDelete()
        rule.runOnIdle { selected = listOf(songs[1]) }
        rule.onNodeWithText(context.getString(CoreCommonR.string.action_delete)).performClick()

        rule.runOnIdle { assertEquals(listOf(songs[1], songs[2]), plays) }
    }

    private fun askToDelete() {
        rule.onNodeWithContentDescription(context.getString(CoreCommonR.string.common_delete_selected)).performClick()
        rule.waitForIdle()
    }
}
