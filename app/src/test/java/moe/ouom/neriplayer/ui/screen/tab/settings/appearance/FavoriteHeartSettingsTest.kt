package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartColors
import moe.ouom.neriplayer.data.model.settings.appearance.FavoriteHeartSource
import moe.ouom.neriplayer.ui.component.settings.HEX_INPUT_TEST_TAG
import moe.ouom.neriplayer.ui.component.song.FavoriteHeartLook
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class FavoriteHeartSettingsTest {
    @get:Rule
    val rule = createComposeRule()

    private var look by mutableStateOf(FavoriteHeartLook())

    @Before
    fun setUp() {
        rule.setContent {
            MaterialTheme {
                Column {
                    FavoriteHeartSettings(
                        look,
                        onEnabledChange = { look = look.copy(enabled = it) },
                        onFilledChange = { look = look.copy(filled = it) },
                        onColorChange = { look = look.copy(color = it) },
                        onSourceChange = { look = look.copy(source = it) }
                    )
                }
            }
        }
    }

    @Test
    fun `presets can be picked and taken back to the default`() {
        rule.onNodeWithContentDescription("Default").assertIsSelected()

        rule.onNodeWithContentDescription("#FF3B00").performClick().assertIsSelected()
        rule.onNodeWithContentDescription("Default").assertIsNotSelected()
        rule.runOnIdle { assertEquals("FF3B00", look.color) }

        rule.onNodeWithContentDescription("Follow theme color").performClick().assertIsSelected()
        rule.onNodeWithText("Color · Follow theme color").assertIsDisplayed()
        rule.runOnIdle { assertEquals(FavoriteHeartColors.THEME, look.color) }

        rule.onNodeWithContentDescription("Default").performClick().assertIsSelected()
        rule.runOnIdle { assertEquals(FavoriteHeartColors.DEFAULT, look.color) }
    }

    @Test
    fun `a typed color is saved without pressing done and cancelling keeps the old one`() {
        rule.onNodeWithContentDescription("Custom color").performClick()
        rule.onNodeWithTag(HEX_INPUT_TEST_TAG).performTextReplacement("3366CC")
        rule.onNodeWithText("Cancel").performClick()
        rule.runOnIdle { assertEquals(FavoriteHeartColors.DEFAULT, look.color) }

        rule.onNodeWithContentDescription("Custom color").assertIsNotSelected().performClick()
        rule.onNodeWithTag(HEX_INPUT_TEST_TAG).performTextReplacement("3366CC")
        rule.onNodeWithText("OK").performClick()
        rule.onNodeWithContentDescription("Custom color").assertIsSelected()
        rule.runOnIdle { assertEquals("3366CC", look.color) }
    }

    @Test
    fun `turning the hearts off folds the choices away and keeps them`() {
        rule.onNodeWithText("Outlined").performClick()
        rule.onNodeWithText("Favorite heart").performClick()
        rule.runOnIdle { assertEquals(FavoriteHeartLook(enabled = false, filled = false), look) }
        rule.onNodeWithText("Outlined").assertDoesNotExist()
        rule.onNodeWithText("Liked source").assertDoesNotExist()

        rule.onNodeWithText("Favorite heart").performClick()
        rule.onNodeWithText("Outlined").assertIsDisplayed()
        rule.runOnIdle { assertEquals(FavoriteHeartLook(filled = false), look) }
    }

    @Test
    fun `shape and source are saved`() {
        rule.onNodeWithText("Outlined").performClick()
        rule.onNodeWithText("NetEase").performClick()
        rule.runOnIdle {
            assertEquals(false, look.filled)
            assertEquals(FavoriteHeartSource.NETEASE, look.source)
        }
    }
}
