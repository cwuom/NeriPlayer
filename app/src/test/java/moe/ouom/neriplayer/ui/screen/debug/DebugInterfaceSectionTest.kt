package moe.ouom.neriplayer.ui.screen.debug

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.ui.screen.tab.settings.component.appearance.InterfaceChoiceSetting
import moe.ouom.neriplayer.ui.screen.tab.settings.component.appearance.interfaceChoiceNameRes
import moe.ouom.neriplayer.util.platform.DeviceInterface
import moe.ouom.neriplayer.util.platform.InterfaceChoice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 手机的设置里没有「界面」，只能从调试页换过去，换过去以后设置里也要能换回来 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h760dp-port-mdpi-finger")
class DebugInterfaceSectionTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Before
    @After
    fun forgetTheChoice() = DeviceInterface.choose(context, InterfaceChoice.Auto)

    private fun show(content: @Composable () -> Unit) = compose.setContent { MaterialTheme { Column { content() } } }

    private fun now(choice: InterfaceChoice) =
        context.getString(AppR.string.debug_interface_switch_desc, context.getString(interfaceChoiceNameRes(choice)))

    private fun pick(choice: InterfaceChoice) {
        compose.onNodeWithText(context.getString(AppR.string.debug_interface_switch)).performClick()
        compose.onNodeWithText(context.getString(interfaceChoiceNameRes(choice))).performClick()
        compose.waitForIdle()
        assertEquals(choice, DeviceInterface.chosen(context))
        compose.onNodeWithText(now(choice)).assertIsDisplayed()
    }

    @Test
    fun theInterfaceCanBeSwitchedOnAPhoneAndBack() {
        show { DebugInterfaceSection() }
        compose.onNodeWithText(now(InterfaceChoice.Auto)).assertIsDisplayed()
        listOf(InterfaceChoice.Tv, InterfaceChoice.Car, InterfaceChoice.Touch, InterfaceChoice.Auto).forEach(::pick)
    }

    @Test
    fun theDebugPageOffersIt() {
        show { DebugHomeScreen(rememberScrollState(), false, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}) }
        compose.onNodeWithText(context.getString(AppR.string.debug_interface_switch)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun thePhoneSettingsShowTheSwitchOnlyWhileSomethingIsChosen() {
        show { InterfaceChoiceSetting() }
        compose.onNodeWithText(context.getString(AppR.string.tv_interface)).assertDoesNotExist()
        compose.runOnIdle { DeviceInterface.choose(context, InterfaceChoice.Touch) }
        compose.onNodeWithText(context.getString(AppR.string.tv_interface)).assertIsDisplayed()
    }
}
