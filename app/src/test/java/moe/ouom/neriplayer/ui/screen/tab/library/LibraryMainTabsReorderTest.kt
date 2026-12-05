package moe.ouom.neriplayer.ui.screen.tab.library

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.BILI
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.FAVORITE
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.LOCAL
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.MY_MUSIC
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.NETEASE
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w600dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibraryMainTabsReorderTest {
    @get:Rule val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val tabs = listOf(LOCAL, FAVORITE, NETEASE, BILI, MY_MUSIC)

    @Test
    fun longPressDragReordersMaterialTabs() = assertLongPressDragMovesLocalAfterFavorite(UiStyle.Material)

    @Test
    fun longPressDragReordersCleanTabs() = assertLongPressDragMovesLocalAfterFavorite(UiStyle.Clean)

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun selectionFollowsTheTabNotItsIndexAndReadersCanMoveTabs() {
        val reorders = mutableListOf<List<LibraryTab>>()
        val selections = mutableListOf<Int>()
        // 不回写新顺序，模拟保存还没生效：显示预览顺序，点击仍要按标签换算回原下标
        render(UiStyle.Material, onSelected = { selections += it }, onReorder = { reorders += it }, applyReorder = false)

        label(FAVORITE).performCustomAccessibilityActionWithLabel(
            context.getString(CoreCommonR.string.library_tab_move_earlier)
        )
        composeRule.waitForIdle()
        // 收藏已显示在第一位，但保存还没生效，源顺序里它仍是下标 1
        label(FAVORITE).performTouchInput { click() }
        composeRule.waitForIdle()

        assertEquals(listOf(listOf(FAVORITE, LOCAL, NETEASE, BILI, MY_MUSIC)), reorders)
        assertEquals("tapping the moved tab selects its page in the source order", listOf(1), selections)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun failedSaveRestoresTheOrderAndOffersOnlyPossibleMoves() {
        render(UiStyle.Material, onReorder = {}, saveSucceeds = false)

        label(FAVORITE).performCustomAccessibilityActionWithLabel(
            context.getString(CoreCommonR.string.library_tab_move_earlier)
        )
        composeRule.waitForIdle()

        // 保存失败后本地重新排回第一位：只能后移，不能前移
        assertEquals(
            listOf(context.getString(CoreCommonR.string.library_tab_move_later)),
            label(LOCAL).fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }
        )
    }

    private fun assertLongPressDragMovesLocalAfterFavorite(style: UiStyle) {
        val reorders = mutableListOf<List<LibraryTab>>()
        render(style, onReorder = { reorders += it })

        label(LOCAL).performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(width * 0.15f, 0f)) }
            up()
        }
        composeRule.waitForIdle()

        assertEquals(LOCAL, reorders.single()[1])
        assertEquals(FAVORITE, reorders.single()[0])
    }

    private fun label(tab: LibraryTab) = composeRule.onNodeWithText(context.getString(tab.labelResId))

    private fun render(
        style: UiStyle,
        onSelected: (Int) -> Unit = {},
        onReorder: (List<LibraryTab>) -> Unit,
        applyReorder: Boolean = true,
        saveSucceeds: Boolean = true
    ) {
        composeRule.setContent {
            NeriTheme(
                followSystemDark = false,
                forceDark = false,
                dynamicColor = false,
                seedColorHex = "#6750A4",
                uiStyle = style,
                animateColors = false
            ) {
                var shown by remember { mutableStateOf(tabs) }
                LibraryMainTabs(
                    tabs = shown,
                    selectedTabIndex = 0,
                    onTabSelected = onSelected,
                    onReorder = { order ->
                        onReorder(order)
                        if (applyReorder && saveSucceeds) shown = order
                        saveSucceeds
                    }
                )
            }
        }
    }
}
