package moe.ouom.neriplayer.ui.component.focus

import androidx.activity.ComponentActivity
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.rules.ActivityScenarioRule
import kotlin.time.Duration

/**
 * 用遥控器、旋钮或键盘操作的界面测试
 *
 * 要在界面打开之前定好：打开以后再切换，已经打开的窗口收不到，第一项就拿不到焦点
 */
internal fun createRemoteControlRule(): AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity> =
    createAndroidComposeRule<ComponentActivity>(ComposeUiTestConfig(testTimeout = Duration.INFINITE, inputMode = InputMode.Keyboard))
