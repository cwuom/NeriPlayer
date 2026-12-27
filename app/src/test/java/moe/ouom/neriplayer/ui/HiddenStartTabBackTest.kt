package moe.ouom.neriplayer.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.navigation.AppStartupDestinationEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

private val Explore = Destinations.Explore.route
private val Library = Destinations.Library.route
private val Settings = Destinations.Settings.route

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class HiddenStartTabBackTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var navController: NavHostController
    private lateinit var mainTabs: AppMainTabNavigator
    private var showExplore by mutableStateOf(true)

    @Test
    fun backLeavesTheAppAfterTheStartTabWasHiddenFromSettings() {
        composeRule.setContent { Host() }
        open(Settings)
        assertStack(Settings, below = Explore)

        composeRule.runOnIdle { showExplore = false }
        assertStack(Settings, below = Library)
        composeRule.runOnIdle {
            assertEquals(listOf(Settings), navController.visibleEntries.value.map { it.destination.route })
        }

        back()
        assertStack(Library, below = null)
        composeRule.runOnIdle { assertFalse(composeRule.activity.isFinishing) }
        back()
        composeRule.runOnIdle { assertTrue(composeRule.activity.isFinishing) }
    }

    @Test
    fun switchingTabsAfterwardsDoesNotPileUpPages() {
        composeRule.setContent { Host() }
        composeRule.waitForIdle()
        composeRule.runOnIdle { showExplore = false }
        assertStack(Library, below = null)

        repeat(2) {
            open(Settings)
            assertStack(Settings, below = Library)
            open(Library)
            assertStack(Library, below = null)
        }

        composeRule.runOnIdle { showExplore = true }
        open(Explore)
        assertStack(Explore, below = Library)
    }

    private fun open(route: String) {
        composeRule.runOnIdle { mainTabs.navigate(route) }
        composeRule.waitForIdle()
    }

    private fun back() {
        composeRule.runOnIdle { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
    }

    private fun assertStack(current: String, below: String?) {
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(current, navController.currentDestination?.route)
            assertEquals(below, navController.previousBackStackEntry?.destination?.route)
            assertEquals(current, mainTabs.selectedRoute)
            assertNull(mainTabs.pendingRoute)
        }
    }

    @Composable
    private fun Host() {
        val controller = rememberNavController()
        val entry by controller.currentBackStackEntryAsState()
        val tabs = rememberAppMainTabNavigator(controller, Explore) { entry?.destination?.route }
        SideEffect {
            navController = controller
            mainTabs = tabs
        }
        AppStartupDestinationEffect(
            navController = controller,
            observedRoute = { entry?.destination?.route },
            showHomeTab = false,
            effectiveStartDestination = if (showExplore) Explore else Library,
            defaultStartDestination = Explore,
            navHostStartDestination = Explore,
            rootRoute = tabs.rootRoute,
            showExploreTab = showExplore
        )
        NavHost(controller, startDestination = Explore) {
            listOf(Explore, Library, Settings).forEach { route -> composable(route) { Text(route) } }
        }
    }
}
