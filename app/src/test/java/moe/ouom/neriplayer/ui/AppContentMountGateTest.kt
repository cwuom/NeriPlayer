package moe.ouom.neriplayer.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class AppContentMountGateTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `the app page is usable in the first frame without waiting for another one`() {
        // 时钟不走：要等下一帧、超时或动画才放出来的页面在这里都看不到
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            AppContentMountGate(Modifier.fillMaxSize()) { Box(Modifier.fillMaxSize().testTag("page")) }
        }

        composeRule.onNodeWithTag("page").assertIsDisplayed()
    }
}
