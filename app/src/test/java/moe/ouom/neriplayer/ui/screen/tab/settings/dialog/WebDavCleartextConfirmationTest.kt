package moe.ouom.neriplayer.ui.screen.tab.settings.dialog

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "de-rDE-w360dp-h260dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WebDavCleartextConfirmationTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `the clean warning stays readable in a narrow and shallow window`() = assertWarningReadable(UiStyle.Clean)

    @Test
    fun `the material warning stays readable in a narrow and shallow window`() = assertWarningReadable(UiStyle.Material)

    private fun assertWarningReadable(style: UiStyle) {
        var confirmations = 0
        composeRule.setContent {
            NeriTheme(
                followSystemDark = false,
                forceDark = false,
                dynamicColor = false,
                seedColorHex = "6750A4",
                uiStyle = style,
                animateColors = false
            ) {
                WebDavCleartextConfirmation(onDismiss = {}, onConfirm = { confirmations++ })
            }
        }
        composeRule.mainClock.advanceTimeBy(500L)

        val warning = composeRule.onNodeWithText(context.getString(AppR.string.webdav_cleartext_confirm_message))
        warning.assertIsDisplayed()
        // 至少看得到两行，剩下的可以滚动
        assertTrue(warning.getBoundsInRoot().height >= 40.dp)

        composeRule.onNodeWithText(context.getString(AppR.string.webdav_cleartext_confirm)).performScrollTo().performClick()
        composeRule.runOnIdle { assertEquals(1, confirmations) }
    }
}
