package moe.ouom.neriplayer.ui.navigation

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land")
class AppNavigationRailFocusTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun useKeys() = InstrumentationRegistry.getInstrumentation().setInTouchMode(false)

    @Test
    fun theLeftKeyLandsOnARailItemAndNotOnTheRailItself() {
        lateinit var input: InputModeManager
        rule.setContent {
            input = LocalInputModeManager.current
            AppAdaptiveNavigationContent(
                useNavigationRail = true,
                showNowPlaying = { false },
                offlineMode = false,
                railContent = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Box(Modifier.size(56.dp).testTag("railItem").clickable {})
                    }
                }
            ) {
                Box(Modifier.fillMaxSize()) { Box(Modifier.size(80.dp).testTag("page").clickable {}) }
            }
        }
        rule.runOnIdle { input.requestInputMode(InputMode.Keyboard) }
        rule.onNodeWithTag("page").requestFocus()
        rule.onRoot().performKeyInput { pressKey(Key.DirectionLeft) }
        rule.onNodeWithTag("railItem").assertIsFocused()
    }
}
