package moe.ouom.neriplayer.ui.screen.tab.settings

import android.app.Application
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.ui.navigation.LocalPredictiveBackPreviewEnabled
import moe.ouom.neriplayer.ui.screen.tab.settings.navigation.settingsPageTransitionSceneTag
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SETTINGS_SPLIT_NAVIGATION_PANE_TAG
import moe.ouom.neriplayer.ui.screen.tab.settings.page.SettingsPage
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import moe.ouom.neriplayer.common.R as CoreCommonR

/** The whole settings screen, from the start page to a page and back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "sw400dp-w400dp-h6000dp")
class SettingsScreenTest {
    @get:Rule(order = 0)
    val app = SettingsAppRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var requestedPage by mutableStateOf<SettingsPage?>(null)
    private var visible by mutableStateOf(true)
    private var returns = 0

    @Test
    fun `a row of the start page opens its page and Back closes it`() {
        showSettings()
        assertEquals(0, backButtons())

        open(SettingsPage.Theme)
        assertEquals(1, backButtons())
        open(SettingsPage.ThemePalette)
        goBack()
        assertEquals(1, backButtons())
        goBack()

        assertEquals(0, backButtons())
        assertEquals(0, returns)
    }

    @Test
    fun `Back from AI returns to the page it was opened from`() {
        showSettings()

        open(SettingsPage.Lyrics)
        open(SettingsPage.Ai)
        assertEquals(listOf(SettingsPage.Ai), scenes())
        goBack()
        assertEquals(listOf(SettingsPage.Lyrics), scenes())
        goBack()
        assertEquals(listOf<SettingsPage?>(null), scenes())

        open(SettingsPage.Ai)
        goBack()
        assertEquals(listOf<SettingsPage?>(null), scenes())
    }

    @Test
    fun `the back gesture on AI previews the page it returns to`() {
        showSettings()
        open(SettingsPage.Lyrics)
        open(SettingsPage.Ai)
        val dispatcher = composeRule.activity.onBackPressedDispatcher

        composeRule.runOnIdle { dispatcher.dispatchOnBackStarted(backEvent(0f)) }
        composeRule.runOnIdle { dispatcher.dispatchOnBackProgressed(backEvent(0.5f)) }
        composeRule.waitForIdle()
        assertEquals(listOf(SettingsPage.Lyrics, SettingsPage.Ai), scenes())

        goBack()
        assertEquals(listOf(SettingsPage.Lyrics), scenes())
    }

    @Test
    fun `a page asked for from outside returns there on Back`() {
        requestedPage = SettingsPage.Storage
        showSettings()
        assertEquals(null, requestedPage)
        assertEquals(1, backButtons())

        goBack()

        assertEquals(1, returns)
        assertEquals(0, backButtons())
    }

    @Test
    fun `leaving the settings tab forgets where the page was opened from`() {
        showSettings()
        composeRule.runOnIdle { requestedPage = SettingsPage.Storage }
        assertEquals(1, backButtons())
        composeRule.runOnIdle { visible = false }
        composeRule.runOnIdle { visible = true }

        goBack()

        assertEquals(0, returns)
        assertEquals(0, backButtons())
    }

    @Test
    @Config(qualifiers = "sw900dp-w1200dp-h3000dp")
    fun `a wide window shows the start page next to the open page`() {
        showSettings()

        open(SettingsPage.Storage)

        composeRule.onAllNodes(hasText(text(CoreCommonR.string.settings_title))).onFirst().assertIsDisplayed()
        composeRule.onAllNodes(hasText(text(SettingsPage.Theme.titleRes)) and hasClickAction()).onFirst()
            .assertIsDisplayed()
        assertEquals(0, backButtons())

        val pane = composeRule.onAllNodesWithTag(SETTINGS_SPLIT_NAVIGATION_PANE_TAG).onFirst()
            .getUnclippedBoundsInRoot()
        val toggle = composeRule.onNodeWithContentDescription(text(CoreCommonR.string.settings_theme_toggle_dark))
            .assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("split home theme action should trail its title: $toggle", toggle.left > pane.left + (pane.right - pane.left) / 2f)
        assertTrue("split home theme action should stay in its pane: $toggle / $pane", toggle.right <= pane.right)
    }

    @Test
    @Config(qualifiers = "sw900dp-w1200dp-h3000dp")
    fun `a wide window offers Back on AI only when the lyrics page opened it`() {
        showSettings()
        open(SettingsPage.Lyrics)

        linksTo(SettingsPage.Ai).onLast().performClick()
        assertEquals(1, backButtons())
        goBack()
        composeRule.onNode(hasText(text(SettingsPage.LyricOffsets.titleRes)) and hasClickAction()).assertExists()
        assertEquals(0, backButtons())

        open(SettingsPage.Ai)
        assertEquals(0, backButtons())
    }

    private fun showSettings(
        style: UiStyle = UiStyle.Material,
        onThemeToggleRequest: (Offset, Float) -> Unit = { _, _ -> }
    ) {
        composeRule.setContent {
            NeriTheme(
                followSystemDark = false, forceDark = false, dynamicColor = false,
                seedColorHex = "885522", uiStyle = style, animateColors = false
            ) {
                CompositionLocalProvider(LocalPredictiveBackPreviewEnabled provides true) {
                    SettingsScreen(
                        listState = rememberLazyListState(),
                        bindings = rememberTestSettingsBindings(
                            testSettingsEnvironment(
                                requestedPage = requestedPage,
                                onPageRequestConsumed = { requestedPage = null },
                                onReturnFromShortcut = { returns++ },
                                settingsVisible = { visible },
                                onThemeToggleRequest = onThemeToggleRequest
                            )
                        ),
                        isActive = true,
                        onNavigateToDownloadManager = {},
                        reselectRequests = null
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `theme action sits in the trailing app bar slot in material`() = assertThemeActionTrailing(UiStyle.Material)

    @Test
    fun `theme action sits in the trailing app bar slot in clean`() = assertThemeActionTrailing(UiStyle.Clean)

    private fun assertThemeActionTrailing(style: UiStyle) {
        var requests = 0
        var origin = Offset.Zero
        var radius = 0f
        showSettings(style = style) { requestedOrigin, requestedRadius ->
            requests += 1
            origin = requestedOrigin
            radius = requestedRadius
        }

        val toggle = composeRule.onNodeWithContentDescription(text(CoreCommonR.string.settings_theme_toggle_dark))
            .assertIsDisplayed()
        val toggleNode = toggle.fetchSemanticsNode()
        val toggleBounds = toggle.getUnclippedBoundsInRoot()
        val titleBounds = composeRule.onAllNodes(hasText(text(CoreCommonR.string.settings_title))).onFirst()
            .assertIsDisplayed().getUnclippedBoundsInRoot()
        val rootBounds = composeRule.onRoot().getUnclippedBoundsInRoot()
        assertTrue(
            "theme action should sit to the right of the title: title=$titleBounds toggle=$toggleBounds",
            toggleBounds.left > titleBounds.right
        )
        assertTrue(
            "theme action should sit at the trailing edge: toggle=$toggleBounds root=$rootBounds",
            toggleBounds.left > rootBounds.left + (rootBounds.right - rootBounds.left) / 2f
        )

        toggle.performClick()
        composeRule.runOnIdle {
            assertEquals(1, requests)
            assertTrue(
                "reveal should anchor at the toggle center: origin=$origin center=${toggleNode.boundsInWindow.center}",
                (origin - toggleNode.boundsInWindow.center).getDistance() < 1f
            )
            assertTrue("reveal should cover the toggle: radius=$radius", radius > 0f)
        }
    }

    private fun linksTo(page: SettingsPage) =
        composeRule.onAllNodes(hasText(text(page.titleRes)) and hasClickAction())

    private fun open(page: SettingsPage) {
        linksTo(page).onFirst().performClick()
        composeRule.waitForIdle()
    }

    /** The pages on screen, null for the start page; two while one slides over the other. */
    private fun scenes(): List<SettingsPage?> {
        composeRule.waitForIdle()
        return (listOf(null) + SettingsPage.entries).filter { page ->
            composeRule.onAllNodesWithTag(settingsPageTransitionSceneTag(page)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun backEvent(progress: Float) =
        BackEventCompat(touchX = 0f, touchY = 0f, progress = progress, swipeEdge = BackEventCompat.EDGE_LEFT)

    private fun goBack() {
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
    }

    private fun backButtons(): Int {
        composeRule.waitForIdle()
        return composeRule.onAllNodesWithContentDescription(text(CoreCommonR.string.action_back))
            .fetchSemanticsNodes().size
    }

    private fun text(id: Int) = composeRule.activity.getString(id)
}
