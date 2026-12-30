package moe.ouom.neriplayer.ui.navigation

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.navigateToLocalArtist
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LocalArtistDetailNavigationTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `navigateToLocalArtist preserves special characters, deduplicates same artist, and replaces on switch`() {
        lateinit var navController: NavHostController
        val observedArtists = mutableListOf<String>()

        composeRule.setContent {
            navController = rememberNavController()
            NavHost(
                navController = navController,
                startDestination = Destinations.Library.route
            ) {
                composable(Destinations.Library.route) {}
                composable(
                    route = Destinations.LocalArtistDetail.route,
                    arguments = listOf(navArgument("artistName") { type = NavType.StringType })
                ) { entry ->
                    observedArtists += entry.arguments?.getString("artistName").orEmpty()
                }
            }
        }

        val specialArtist = "AC/DC 100% ?#周杰伦"
        composeRule.runOnIdle { navController.navigateToLocalArtist(specialArtist) }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(Destinations.LocalArtistDetail.route, navController.currentDestination?.route)
            assertEquals(specialArtist, navController.currentBackStackEntry?.arguments?.getString("artistName"))
        }

        // 同一歌手（忽略大小写与前后空白）不重复入栈
        val entryBeforeDuplicate = composeRule.runOnIdle { navController.currentBackStackEntry?.id }
        composeRule.runOnIdle { navController.navigateToLocalArtist("  ac/dc 100% ?#周杰伦  ") }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(entryBeforeDuplicate, navController.currentBackStackEntry?.id)
        }

        // 切换到另一位本地歌手时替换当前详情页，一次返回即可回到主标签页
        composeRule.runOnIdle { navController.navigateToLocalArtist("宇多田ヒカル") }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals("宇多田ヒカル", navController.currentBackStackEntry?.arguments?.getString("artistName"))
            navController.popBackStack()
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(Destinations.Library.route, navController.currentDestination?.route)
        }
    }
}
