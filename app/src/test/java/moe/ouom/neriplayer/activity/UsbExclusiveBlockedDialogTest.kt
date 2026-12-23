package moe.ouom.neriplayer.activity

import android.app.Application
import androidx.compose.runtime.mutableStateOf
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
class UsbExclusiveBlockedDialogTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val message = context.getString(CoreCommonR.string.settings_usb_exclusive_issue_device)
    private val calls = mutableListOf<String>()
    private val playing = mutableStateOf(false)

    @Test
    fun `dialog explains the failure and offers to continue or cancel`() {
        show()

        rule.onNodeWithText(message).assertIsDisplayed()
        rule.onNodeWithText(context.getString(CoreCommonR.string.player_usb_exclusive_blocked_hint)).assertIsDisplayed()
        rule.onNodeWithText(context.getString(CoreCommonR.string.player_usb_exclusive_turn_off_and_play)).performClick()
        rule.onNodeWithText(context.getString(CoreCommonR.string.action_cancel)).performClick()
        assertEquals(listOf("continue", "dismiss"), calls)
    }

    @Test
    fun `dialog closes itself once playback runs again`() {
        show()
        assertEquals(emptyList<String>(), calls)

        playing.value = true
        rule.waitForIdle()

        assertEquals(listOf("dismiss"), calls)
    }

    private fun show() {
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "885522", uiStyle = UiStyle.Clean, animateColors = false) {
                UsbExclusiveBlockedDialog(
                    message = message,
                    playing = playing.value,
                    onContinueOnSystemOutput = { calls += "continue" },
                    onDismiss = { calls += "dismiss" }
                )
            }
        }
        rule.mainClock.advanceTimeBy(500L)
    }
}
