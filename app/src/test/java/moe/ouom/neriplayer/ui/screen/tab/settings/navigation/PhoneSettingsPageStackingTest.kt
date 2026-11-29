package moe.ouom.neriplayer.ui.screen.tab.settings.navigation

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.max
import kotlin.math.min
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.theme.CleanDesignTokens
import moe.ouom.neriplayer.ui.theme.LocalNeriDesign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** iOS 推入转场里两页会重叠，用命中测试确认哪一页画在上面 */
@RunWith(AndroidJUnit4::class)
class PhoneSettingsPageStackingTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var activePage by mutableStateOf<SettingsPage?>(null)
    private var pressedPage: SettingsPage? = null
    private var pressed = false

    @Before
    fun setHost() {
        composeRule.setContent {
            CompositionLocalProvider(LocalNeriDesign provides CleanDesignTokens.copy(enhancedEffects = true)) {
                PhoneSettingsPageTransitionHost(
                    activePage = activePage,
                    isolateAdvancedGlassTransitions = false,
                    backEnabled = false,
                    onBack = {}
                ) { page ->
                    Box(
                        Modifier
                            .fillMaxSize()
                            .pointerInput(page) {
                                awaitPointerEventScope {
                                    while (true) {
                                        if (awaitPointerEvent().type == PointerEventType.Press) {
                                            pressedPage = page
                                            pressed = true
                                        }
                                    }
                                }
                            }
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `pushed pages slide in above the page they cover`() {
        assertEquals(SettingsPage.About, topPageWhileNavigating(to = SettingsPage.About))
        assertEquals(SettingsPage.AppUpdate, topPageWhileNavigating(to = SettingsPage.AppUpdate))
    }

    @Test
    fun `parent reached by going back stays below its own leaving page`() {
        navigate(to = SettingsPage.About)
        navigate(to = SettingsPage.AppUpdate)
        assertEquals(SettingsPage.AppUpdate, topPageWhileNavigating(to = SettingsPage.About))

        // About 是从子页返回时重新进场的，再返回首页时它仍要盖在首页上面滑出
        assertEquals(SettingsPage.About, topPageWhileNavigating(to = null))
    }

    @Test
    fun `repeated nested round trips keep the leaving page on top`() {
        repeat(2) {
            navigate(to = SettingsPage.About)
            navigate(to = SettingsPage.AppUpdate)
            navigate(to = SettingsPage.About)
            assertEquals(SettingsPage.About, topPageWhileNavigating(to = null))
        }
    }

    private fun navigate(to: SettingsPage?) {
        composeRule.runOnIdle { activePage = to }
        composeRule.waitForIdle()
    }

    private fun topPageWhileNavigating(to: SettingsPage?): SettingsPage? {
        val from = composeRule.runOnIdle { activePage }
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.runOnIdle { activePage = to }
            val overlap = advanceUntilOverlapping(from, to)

            pressed = false
            composeRule.onRoot().performTouchInput {
                down(Offset((overlap.first + overlap.second) / 2f, centerY))
                up()
            }
            composeRule.waitForIdle()
            assertTrue("重叠区域没有收到按下事件", pressed)
            return pressedPage
        } finally {
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()
        }
    }

    /** 逐帧推进到两页都在场且明显重叠，返回重叠区间的左右边界 */
    private fun advanceUntilOverlapping(from: SettingsPage?, to: SettingsPage?): Pair<Float, Float> {
        var last = "未开始"
        repeat(MAX_PROBE_FRAMES) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            val leaving = sceneBounds(from)
            val entering = sceneBounds(to)
            if (leaving != null && entering != null) {
                val left = max(leaving.left, entering.left)
                val right = min(leaving.right, entering.right)
                if (right - left > leaving.width * MIN_OVERLAP_FRACTION) return left to right
                last = "leaving=$leaving entering=$entering"
            } else {
                last = composeRule.onRoot(useUnmergedTree = true).printToString()
            }
        }
        throw AssertionError("转场中途两页没有重叠: $last")
    }

    private fun sceneBounds(page: SettingsPage?): Rect? =
        composeRule.onAllNodesWithTag(settingsPageTransitionSceneTag(page), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .singleOrNull()
            ?.boundsInRoot

    private companion object {
        // 推入 420ms、返回 380ms，按 16ms 一帧足够覆盖整段转场
        const val MAX_PROBE_FRAMES = 30
        const val MIN_OVERLAP_FRACTION = 0.15f
    }
}
