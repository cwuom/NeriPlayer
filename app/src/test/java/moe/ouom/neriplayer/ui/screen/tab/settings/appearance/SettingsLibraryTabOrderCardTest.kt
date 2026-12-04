package moe.ouom.neriplayer.ui.screen.tab.settings.appearance

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.BILI
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.FAVORITE
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.LOCAL
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab.NETEASE
import moe.ouom.neriplayer.ui.theme.NeriTheme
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

    private fun handle(tab: LibraryTab): SemanticsNodeInteraction {
        val description = context.getString(CoreCommonR.string.home_reorder_section, context.getString(tab.labelResId))
        return composeRule.onNodeWithContentDescription(description)
    }

    private fun render(
        customized: Boolean,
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
                    onReset = onReset
                )
            }
        }
    }
}
