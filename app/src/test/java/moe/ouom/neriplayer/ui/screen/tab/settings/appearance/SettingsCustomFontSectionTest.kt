package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.screen.tab.settings.cards.SettingsCustomFontControls
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN-w400dp-h800dp")
class SettingsCustomFontSectionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val clicks = mutableListOf<String>()
    private var importing by mutableStateOf(false)
    private var path by mutableStateOf<String?>("/files/custom_font/font_1.ttf")
    private var name by mutableStateOf<String?>("霞鹜文楷.ttf")

    @Before
    fun showSection() = composeRule.setContent {
        NeriTheme(
            followSystemDark = false, forceDark = false, dynamicColor = false,
            seedColorHex = "885522", animateColors = false
        ) {
            Column {
                SettingsCustomFontSection(
                    fontPath = path,
                    fontName = name,
                    controls = SettingsCustomFontControls(importing, { clicks += "pick" }, { clicks += "reset" })
                )
            }
        }
    }

    @Test
    fun `shows the font name and both actions work`() {
        composeRule.onNodeWithText("霞鹜文楷.ttf").assertIsDisplayed().performClick()
        composeRule.onNodeWithText(text(CoreCommonR.string.settings_custom_font_reset)).performClick()

        assertEquals(listOf("pick", "reset"), clicks)
    }

    @Test
    fun `nothing can be pressed while a font is imported`() {
        composeRule.runOnIdle { importing = true }

        composeRule.onNodeWithText(text(CoreCommonR.string.settings_custom_font_importing)).assertIsDisplayed().performClick()
        composeRule.onNodeWithText(text(CoreCommonR.string.settings_custom_font_reset)).performClick()

        assertEquals(emptyList<String>(), clicks)
    }

    @Test
    fun `a font without a name shows its file and the system font has no reset`() {
        composeRule.runOnIdle { name = null }
        composeRule.onNodeWithText("font_1.ttf").assertIsDisplayed()

        composeRule.runOnIdle { path = null }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(text(CoreCommonR.string.settings_custom_font_default)).assertIsDisplayed()
        composeRule.onNodeWithText(text(CoreCommonR.string.settings_custom_font_reset)).assertDoesNotExist()
    }

    private fun text(id: Int) = application.getString(id)
}
