package moe.ouom.neriplayer.ui.screen.recognition

import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.navigation.AppNavigationGraphPresentation
import moe.ouom.neriplayer.ui.navigation.transparentDetailEnterTransition
import moe.ouom.neriplayer.ui.navigation.transparentDetailExitTransition
import moe.ouom.neriplayer.ui.navigation.transparentDetailPopEnterTransition
import moe.ouom.neriplayer.ui.navigation.transparentDetailPopExitTransition

internal fun NavGraphBuilder.registerSongRecognitionRoute(
    navController: NavHostController,
    presentation: AppNavigationGraphPresentation
) {
    val feedback = presentation.coherentFeedbackEnabled
    composable(
        route = Destinations.SongRecognition.route,
        enterTransition = { transparentDetailEnterTransition(feedback) },
        exitTransition = { transparentDetailExitTransition(feedback) },
        popEnterTransition = { transparentDetailPopEnterTransition(feedback) },
        popExitTransition = { transparentDetailPopExitTransition(feedback) }
    ) {
        presentation.renderScene(this, Destinations.SongRecognition.route) {
            SongRecognitionScreen(onBack = { navController.popBackStack() })
        }
    }
}
