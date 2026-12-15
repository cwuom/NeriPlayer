package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.BILI
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.FAVORITE
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.LOCAL
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.NETEASE
import moe.ouom.neriplayer.ui.theme.NeriTheme
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w480dp-h1200dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsLibraryTabOrderCardTest {
    @get:Rule val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val tabs = listOf(LOCAL, FAVORITE, NETEASE, BILI)

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun accessibilityMoveReordersTabsAndFirstTabCannotMoveUp() {
        val reorders = mutableListOf<List<LibraryTab>>()
        render(customized = false, onReorder = { reorders += it })

        assertEquals(
            listOf(context.getString(CoreCommonR.string.home_move_down)),
            handle(LOCAL).fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }
        )
        handle(LOCAL).performCustomAccessibilityActionWithLabel(context.getString(CoreCommonR.string.home_move_down))
        composeRule.waitForIdle()

        assertEquals(listOf(listOf(FAVORITE, LOCAL, NETEASE, BILI)), reorders)
    }

    @Test
    fun draggedRowStopsAtTheLastSlotWhenTheFingerGoesPastTheList() {
        val reorders = mutableListOf<List<LibraryTab>>()
        render(customized = false, onReorder = { reorders += it })
        val startTop = label(NETEASE).getBoundsInRoot().top
        val lastSlotTop = label(BILI).getBoundsInRoot().top

        // ListItem 会合并子节点语义，按合并后的节点会点到整行中间而不是手柄
        handle(NETEASE, useUnmergedTree = true).performTouchInput {
            down(center)
            repeat(20) { moveBy(androidx.compose.ui.geometry.Offset(0f, 50f)) }
        }
        composeRule.waitForIdle()
        val draggedTop = label(NETEASE).getBoundsInRoot().top
        handle(NETEASE, useUnmergedTree = true).performTouchInput { up() }
        composeRule.waitForIdle()

        // 手指拖了 1000px，行只能停在最后一格，不能跟出列表被卡片裁掉
        assertTrue(
            "dragged row rests on the last slot: from $startTop to $draggedTop, last slot $lastSlotTop",
            abs(draggedTop.value - lastSlotTop.value) <= 2f
        )
        assertEquals(listOf(listOf(LOCAL, FAVORITE, BILI, NETEASE)), reorders)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun ctrlArrowOnTheFocusedHandleMovesTheRow() {
        val reorders = mutableListOf<List<LibraryTab>>()
        render(customized = false, onReorder = { reorders += it })
        val localHandle = handle(LOCAL, useUnmergedTree = true)
        localHandle.requestFocus()

        // 单独的方向键只切换焦点（落到收藏的手柄上），不移动
        localHandle.performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.waitForIdle()
        assertTrue(reorders.isEmpty())
        handle(FAVORITE, useUnmergedTree = true).performKeyInput {
            withKeyDown(Key.CtrlLeft) { pressKey(Key.DirectionDown) }
        }
        composeRule.waitForIdle()

        assertEquals(listOf(listOf(LOCAL, NETEASE, FAVORITE, BILI)), reorders)
    }

    @Test
    fun handlesStayInertUntilTheSavedOrderIsRead() {
        val reorders = mutableListOf<List<LibraryTab>>()
        render(customized = false, reorderEnabled = false, onReorder = { reorders += it })

        assertTrue(handle(LOCAL).fetchSemanticsNode().config[SemanticsActions.CustomActions].isEmpty())
        handle(NETEASE, useUnmergedTree = true).performTouchInput {
            down(center)
            repeat(5) { moveBy(androidx.compose.ui.geometry.Offset(0f, 50f)) }
            up()
        }
        composeRule.waitForIdle()

        assertTrue(reorders.isEmpty())
    }

    @Test
    fun resetIsOfferedOnlyForASavedOrder() {
        render(customized = false)
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.settings_library_tab_order_reset))
            .assertDoesNotExist()
    }

    @Test
    fun resetClearsTheSavedOrder() {
        var reset = false
        render(customized = true, onReset = { reset = true })

        composeRule.onNodeWithText(context.getString(CoreCommonR.string.settings_library_tab_order_reset))
            .performClick()
        composeRule.waitForIdle()

        assertTrue(reset)
    }

    private fun label(tab: LibraryTab) = composeRule.onNodeWithText(context.getString(tab.labelResId))

    private fun handle(tab: LibraryTab, useUnmergedTree: Boolean = false): SemanticsNodeInteraction {
        val description = context.getString(CoreCommonR.string.home_reorder_section, context.getString(tab.labelResId))
        return composeRule.onNodeWithContentDescription(description, useUnmergedTree = useUnmergedTree)
    }

    private fun render(
        customized: Boolean,
        reorderEnabled: Boolean = true,
        onReorder: (List<LibraryTab>) -> Unit = {},
        onReset: () -> Unit = {}
    ) {
        composeRule.setContent {
            NeriTheme(
                followSystemDark = false,
                forceDark = false,
                dynamicColor = false,
                seedColorHex = "#6750A4",
                animateColors = false
            ) {
                SettingsLibraryTabOrderCard(
                    tabs = tabs,
                    customized = customized,
                    onReorder = onReorder,
                    onReset = onReset,
                    reorderEnabled = reorderEnabled
                )
            }
        }
    }
}
