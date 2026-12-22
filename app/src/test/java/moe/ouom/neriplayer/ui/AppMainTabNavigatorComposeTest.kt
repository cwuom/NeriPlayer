package moe.ouom.neriplayer.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.navigation.AppBottomBarPresentation
import moe.ouom.neriplayer.ui.navigation.AppNavigationRail
import moe.ouom.neriplayer.ui.navigation.MainTabReselectEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w841dp-h674dp-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppMainTabNavigatorComposeTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var mainTabs: AppMainTabNavigator
    private var unfolded by mutableStateOf(false)
    private var homeReselects = 0

    @Test
    fun railCreatedWhileHomeIsOpenKeepsHighlightAndContentTogether() {
        composeRule.setContent { TabHost() }
        composeRule.runOnIdle { unfolded = true }

        repeat(2) {
            tap(Destinations.Explore)
            assertShowing(Destinations.Explore)
            tap(Destinations.Home)
            assertShowing(Destinations.Home)
        }
    }

    @Test
    fun leavingAndReturningWithinOneFrameDoesNotLeaveAPendingTab() {
        composeRule.setContent { TabHost() }
        composeRule.runOnIdle {
            unfolded = true
            mainTabs.onClicked(Destinations.Explore.route)
            mainTabs.onClicked(Destinations.Home.route)
        }

        assertShowing(Destinations.Home)
        tap(Destinations.Home)
        composeRule.runOnIdle { assertEquals("残留的跳转不应吞掉重复点击回顶", 1, homeReselects) }
    }

    private fun tap(destination: Destinations) {
        composeRule.onNodeWithTag("appNavigationItem_${destination.route}").performClick()
        composeRule.waitForIdle()
    }

    private fun assertShowing(destination: Destinations) {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("appNavigationItem_${destination.route}").assertIsSelected()
        composeRule.onNodeWithText("page ${destination.route}").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(destination.route, mainTabs.selectedRoute)
            assertNull(mainTabs.pendingRoute)
        }
    }

    @Composable
    private fun TabHost() = MaterialTheme {
        val navController = rememberNavController()
        val entry by navController.currentBackStackEntryAsState()
        val tabs = rememberAppMainTabNavigator(navController, Destinations.Home.route) { entry?.destination?.route }
        SideEffect { mainTabs = tabs }
        MainTabReselectEffect(tabs.reselectDispatcher.requestsFor(Destinations.Home.route)) { homeReselects++ }
        Row {
            if (unfolded) {
                AppNavigationRail(
                    AppBottomBarPresentation(
                        items = listOf(Destinations.Home to Icons.Outlined.Home, Destinations.Explore to Icons.Outlined.Explore),
                        currentDestination = { entry?.destination },
                        showNowPlaying = { false },
                        offlineMode = false,
                        alwaysUseNewTabStyle = false,
                        backgroundImageUri = null
                    ),
                    onMainTabSelected = tabs::onClicked
                )
            }
            NavHost(navController, startDestination = Destinations.Home.route) {
                composable(Destinations.Home.route) { Text("page home") }
                composable(Destinations.Explore.route) { Text("page explore") }
            }
        }
    }
}
