package moe.ouom.neriplayer.activity

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w400dp-h900dp")
class MixedPlaybackNoticeDialogTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val calls = mutableListOf<String>()

    @Test
    fun `clean dialog lets the user keep both sounds or only the music`() = verify(UiStyle.Clean)

    @Test
    fun `material dialog lets the user keep both sounds or only the music`() = verify(UiStyle.Material)

    private fun verify(style: UiStyle) {
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "885522", uiStyle = style, animateColors = false) {
                MixedPlaybackNoticeDialog(onTurnOff = { calls += "off" }, onDismiss = { calls += "keep" })
            }
        }
        rule.mainClock.advanceTimeBy(500L)

        text(CoreCommonR.string.player_mixed_playback_notice_title).assertIsDisplayed()
        text(CoreCommonR.string.player_mixed_playback_notice_message).assertIsDisplayed()
        text(CoreCommonR.string.player_mixed_playback_turn_off).performClick()
        text(CoreCommonR.string.action_ok).performClick()
        assertEquals(listOf("off", "keep"), calls)
    }

    private fun text(id: Int) = rule.onNodeWithText(context.getString(id))
}
