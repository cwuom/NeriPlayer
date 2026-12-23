package moe.ouom.neriplayer.ui.navigation

import androidx.compose.runtime.remember
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.screen.mod.page.ModLinkScreen

/** 模组的页面。同一个模组的几页可以一层层打开，每一页各是一项 */
internal fun NavGraphBuilder.registerModRoutes(navController: NavHostController, presentation: AppNavigationGraphPresentation) {
    val feedback = presentation.coherentFeedbackEnabled
    composable(
        route = Destinations.ModPage.route,
        arguments = listOf(navArgument("link") { type = NavType.StringType }),
        enterTransition = { transparentDetailEnterTransition(feedback) },
        exitTransition = { transparentDetailExitTransition(feedback) },
        popEnterTransition = { transparentDetailPopEnterTransition(feedback) },
        popExitTransition = { transparentDetailPopExitTransition(feedback) }
    ) { entry ->
        val link = remember(entry) { entry.arguments?.getString("link")?.let(ModPageLink::decode) }
        presentation.renderScene(this, Destinations.ModPage.route) {
            if (link != null) ModLinkScreen(link, { navController.popBackStack() }, presentation.offlineMode)
        }
    }
}
