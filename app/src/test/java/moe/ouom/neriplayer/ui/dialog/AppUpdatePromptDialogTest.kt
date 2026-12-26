package moe.ouom.neriplayer.ui.dialog

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.core.update.AppUpdateError
import moe.ouom.neriplayer.core.update.AppUpdateState
import moe.ouom.neriplayer.core.update.AppUpdateTestFixtures
import moe.ouom.neriplayer.core.update.download.AppUpdateProgress
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.theme.NeriMotionStyle
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppUpdatePromptDialogTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val originalCleanMotion = NeriMotionStyle.clean
    private val contentVisible = mutableStateOf(true)
    private val actions = mutableListOf<String>()
    private val candidate = AppUpdateTestFixtures.candidate()

    @After
    fun restoreFixture() {
        try {
            composeRule.runOnIdle { contentVisible.value = false }
            composeRule.waitForIdle()
        } finally {
            NeriMotionStyle.clean = originalCleanMotion
        }
    }

    @Test
    fun `available update offers skip as the only secondary action at full slot width`() {
        render(AppUpdateState.Available(candidate))

        // 稍后曾和跳过挤在同一个胶囊里靠左排列；暂不更新改由点外部或返回关闭
        dialogActions().assertCountEquals(2)
        val update = action(R.string.app_update_prompt_update)
        val skip = action(R.string.app_update_prompt_skip)
        assertSameSlotWidth(update, skip)

        skip.performClick()
        composeRule.runOnIdle { assertEquals(listOf("skip"), actions) }
    }

    @Test
    fun `downloading update keeps cancel at full slot width`() {
        val progress = AppUpdateProgress(AppUpdateProgress.Stage.Download, 40, 100, usingDelta = false)
        render(AppUpdateState.Downloading(candidate, progress))

        dialogActions().assertCountEquals(2)
        assertSameSlotWidth(action(R.string.app_update_prompt_background), action(R.string.app_update_action_cancel))
    }

    @Test
    fun `nothing can be installed while a new check is running`() {
        render(AppUpdateState.Checking)

        composeRule.onNode(hasText(application.getString(R.string.app_update_status_checking))).assertExists()
        action(R.string.app_update_prompt_update).assertIsNotEnabled()
    }

    @Test
    fun `a blocked download offers the proxy instead of skipping the version`() {
        render(AppUpdateState.Failed(AppUpdateError.Network, candidate), offersProxy = true)

        dialogActions().assertCountEquals(2)
        val proxy = action(R.string.app_update_action_use_proxy)
        assertSameSlotWidth(action(R.string.app_update_action_retry), proxy)

        proxy.performClick()
        composeRule.runOnIdle { assertEquals(listOf("proxy"), actions) }
    }

    private fun render(state: AppUpdateState, offersProxy: Boolean = false) {
        composeRule.setContent {
            if (contentVisible.value) {
                NeriTheme(
                    followSystemDark = false,
                    forceDark = false,
                    dynamicColor = false,
                    seedColorHex = "6750A4",
                    uiStyle = UiStyle.Clean,
                    animateColors = false
                ) {
                    AppUpdatePromptDialog(
                        candidate = candidate,
                        state = state,
                        onUpdate = { actions += "update" },
                        onCancel = { actions += "cancel" },
                        onRetry = { actions += "retry" },
                        onSkip = { actions += "skip" },
                        onDismiss = { actions += "dismiss" },
                        onUseProxy = if (offersProxy) ({ actions += "proxy" }) else null
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()
    }

    private fun dialogActions() = composeRule.onAllNodes(hasClickAction() and hasAnyAncestor(isDialog()))

    private fun action(label: Int): SemanticsNodeInteraction =
        composeRule.onNode(hasText(application.getString(label)) and hasClickAction())

    private fun assertSameSlotWidth(primary: SemanticsNodeInteraction, secondary: SemanticsNodeInteraction) {
        val primaryBounds = primary.fetchSemanticsNode().boundsInRoot
        val secondaryBounds = secondary.fetchSemanticsNode().boundsInRoot
        assertEquals(
            "secondary action must fill its pill like the primary one: primary=$primaryBounds secondary=$secondaryBounds",
            primaryBounds.width,
            secondaryBounds.width,
            1f
        )
    }
}
