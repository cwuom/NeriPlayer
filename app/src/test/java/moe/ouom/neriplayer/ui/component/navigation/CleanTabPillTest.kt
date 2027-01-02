package moe.ouom.neriplayer.ui.component.navigation

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.AppMainTabNavigator
import moe.ouom.neriplayer.ui.rememberAppMainTabNavigator
import moe.ouom.neriplayer.ui.theme.LocalNeriDesign
import moe.ouom.neriplayer.ui.theme.neriDesignTokensFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 底栏的气泡要停在当前页面所属的标签上，用真正的导航栈 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CleanTabPillTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val pill = CleanTabDragState()
    private var enhanced by mutableStateOf(false)
    private var refused by mutableStateOf(false)
    private lateinit var mainTabs: AppMainTabNavigator
    private lateinit var navigator: NavHostController

    @Test
    fun aTabThatReopensItsDetailPageTakesThePillAlong() = reopensDetail()

    @Test
    fun theEnhancedPillStaysOnATabThatReopensItsDetailPage() {
        enhanced = true
        reopensDetail()
    }

    private fun reopensDetail() {
        composeRule.setContent { TabHost() }
        tap(LIBRARY)
        open(DETAIL)
        tap(HOME)
        assertPillOn(HOME)
        tap(LIBRARY)
        composeRule.onNodeWithText("detail").assertIsDisplayed()
        assertPillOn(LIBRARY)
    }

    @Test
    fun aDetailPageOpenedWhileThePillTravelsDoesNotStrandIt() {
        composeRule.setContent { TabHost() }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread { mainTabs.onClicked(Destinations.Library.route) }
        composeRule.mainClock.advanceTimeBy(64)
        composeRule.runOnUiThread { assertTrue("还在路上", pill.pillCenterX.isRunning) }
        composeRule.runOnUiThread { navigator.navigate(DETAIL) }
        composeRule.mainClock.autoAdvance = true
        assertPillOn(LIBRARY)
    }

    @Test
    fun anInterruptedDragLetsThePillGoOnFollowing() {
        composeRule.setContent { TabHost() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BAR).performTouchInput {
            down(Offset(width * 0.2f, centerY))
            moveTo(Offset(width * 0.5f, centerY))
        }
        // 切换视觉效果会重启手势，和屏幕密度变化时一样
        enhanced = true
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertFalse(pill.dragging || pill.pressed) }
        assertPillOn(HOME)
        composeRule.runOnIdle { mainTabs.onClicked(Destinations.Library.route) }
        assertPillOn(LIBRARY)
    }

    @Test
    fun aDragOntoATabThatDoesNotOpenReturnsThePill() {
        refused = true
        composeRule.setContent { TabHost() }
        for (effects in listOf(false, true)) {
            enhanced = effects
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(BAR).performTouchInput {
                down(Offset(width * 0.2f, centerY))
                moveTo(Offset(width * 0.5f, centerY))
                moveTo(Offset(width * 0.85f, centerY))
                up()
            }
            assertPillOn(HOME)
        }
    }

    private fun tap(index: Int) {
        composeRule.onNodeWithTag(BAR).performTouchInput {
            down(Offset(width * (index + 0.5f) / TABS.size, centerY))
            up()
        }
        composeRule.waitForIdle()
    }

    private fun open(route: String) = composeRule.runOnIdle { navigator.navigate(route) }

    private fun assertPillOn(index: Int) {
        composeRule.mainClock.advanceTimeBy(1_500)
        composeRule.runOnIdle {
            val centers = TABS.indices.map { checkNotNull(pill.bounds(it)).center.x }
            assertEquals("各标签中心 $centers", centers[index], pill.pillCenterX.value, 1f)
        }
    }

    @Composable
    private fun TabHost() = MaterialTheme {
        val navController = rememberNavController()
        val entry by navController.currentBackStackEntryAsState()
        val tabs = rememberAppMainTabNavigator(navController, Destinations.Home.route) { entry?.destination?.route }
        SideEffect {
            mainTabs = tabs
            navigator = navController
        }
        CompositionLocalProvider(LocalNeriDesign provides neriDesignTokensFor(UiStyle.Clean).copy(enhancedEffects = enhanced)) {
            Column {
                CleanFloatingTabBar(
                    items = TABS,
                    currentDestination = entry?.destination,
                    onItemSelected = { if (!refused) tabs.onClicked(it.route) },
                    modifier = Modifier.testTag(BAR),
                    ownerRoute = tabs.selectedRoute,
                    tabDrag = pill
                )
                NavHost(navController, startDestination = Destinations.Home.route) {
                    TABS.forEach { (tab, _) -> composable(tab.route) { Text("page ${tab.route}") } }
                    composable(DETAIL) { Text("detail") }
                }
            }
        }
    }

    private companion object {
        const val BAR = "bar"
        const val DETAIL = "detail"
        const val HOME = 0
        const val LIBRARY = 2
        val TABS = listOf(
            Destinations.Home to Icons.Outlined.Home,
            Destinations.Explore to Icons.Outlined.Explore,
            Destinations.Library to Icons.Outlined.LibraryMusic
        )
    }
}
