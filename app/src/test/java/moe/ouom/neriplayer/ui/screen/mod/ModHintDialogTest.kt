package moe.ouom.neriplayer.ui.screen.mod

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
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class ModHintDialogTest {
    @get:Rule
    val rule = createComposeRule()

    private val done = mutableListOf<String>()

    private fun show(style: UiStyle) = rule.setContent {
        NeriTheme(followSystemDark = false, forceDark = false, dynamicColor = false, seedColorHex = "885522", uiStyle = style) {
            ModHintDialog("示例音源", "登录后才能听", "去登录", { done += "close" }) { done += "sign in" }
        }
    }

    @Test
    fun theNameTheWordsAndTheButtonOfTheModAreShown() {
        show(UiStyle.Clean)
        rule.onNodeWithText("示例音源").assertExists()
        rule.onNodeWithText("登录后才能听").assertExists()
        // 名字和这句话都能写成应用的口气，这一行只有应用写得出
        rule.onNodeWithText(ApplicationProvider.getApplicationContext<Application>().getString(CoreCommonR.string.mod_dialog_from, "示例音源")).assertIsDisplayed()
        rule.onNodeWithText("去登录").performClick()
        rule.runOnIdle { assertEquals("the message makes room for the page", listOf("close", "sign in"), done) }
    }

    @Test
    fun theUserCanJustCloseIt() {
        show(UiStyle.Material)
        rule.onNodeWithText(ApplicationProvider.getApplicationContext<Application>().getString(CoreCommonR.string.action_close)).performClick()
        rule.runOnIdle { assertEquals(listOf("close"), done) }
    }
}
