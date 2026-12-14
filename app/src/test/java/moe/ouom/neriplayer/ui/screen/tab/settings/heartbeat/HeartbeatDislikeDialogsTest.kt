package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind
import moe.ouom.neriplayer.data.model.heartbeat.DislikePolicyTemplate
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.DislikeArtistChoice
import moe.ouom.neriplayer.ui.screen.nowplaying.actions.DislikeArtistPickerDialog
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class HeartbeatDislikeDialogsTest {
    @get:Rule val composeRule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `metadata arriving while editing keeps the unsaved policy`() {
        var entry by mutableStateOf(DislikeEntry("netease:1", DislikeKind.SONG, permanent = true))
        var saved: DislikePolicyTemplate? = null
        composeRule.setContent {
            NeriTheme(
                followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "6750A4", uiStyle = UiStyle.Clean, animateColors = false,
            ) {
                DislikeDetailSheet(entry.toListItem(100L), 100L, onSave = { saved = it }, onRemove = {}, onDismiss = {})
            }
        }

        val save = composeRule.onNodeWithText(context.getString(R.string.heartbeat_dislike_save))
        save.assertIsNotEnabled()
        composeRule.onNodeWithText(context.getString(R.string.heartbeat_dislike_mode_temporary))
            .performScrollTo().performClick()
        composeRule.runOnIdle { entry = entry.copy(title = "Updated title") }
        composeRule.onNodeWithText("Updated title").assertExists()
        save.assertIsEnabled().performClick()
        composeRule.runOnIdle {
            assertEquals(DislikePolicyTemplate(false, DislikePolicyDraft.DEFAULT_COUNT), saved)
        }
    }

    @Test
    fun `the last artist in a long credit list can be selected`() {
        val choices = (1..40).map { DislikeArtistChoice("Artist $it", listOf("netease-artist:$it")) }
        var picked: DislikeArtistChoice? = null
        composeRule.setContent {
            NeriTheme(
                followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "6750A4", uiStyle = UiStyle.Material, animateColors = false,
            ) {
                DislikeArtistPickerDialog(choices, emptySet(), onToggle = { picked = it }, onDismiss = {})
            }
        }

        composeRule.onNodeWithText(choices.last().name).performScrollTo().assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(choices.last(), picked) }
    }
}
