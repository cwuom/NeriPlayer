package moe.ouom.neriplayer.ui.screen.calibration

import androidx.compose.runtime.compositionLocalOf
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.navigation.AppNavigationGraphPresentation
import moe.ouom.neriplayer.ui.navigation.transparentDetailEnterTransition
import moe.ouom.neriplayer.ui.navigation.transparentDetailExitTransition
import moe.ouom.neriplayer.ui.navigation.transparentDetailPopEnterTransition
import moe.ouom.neriplayer.ui.navigation.transparentDetailPopExitTransition

/** 打开耳机校准页的回调，由导航宿主提供 */
internal val LocalOpenHeadphoneCalibration = compositionLocalOf<(() -> Unit)?> { null }

internal fun NavGraphBuilder.registerHeadphoneCalibrationRoute(navController: NavHostController, presentation: AppNavigationGraphPresentation) {
    val feedback = presentation.coherentFeedbackEnabled
    composable(
        route = Destinations.HeadphoneCalibration.route,
        enterTransition = { transparentDetailEnterTransition(feedback) },
        exitTransition = { transparentDetailExitTransition(feedback) },
        popEnterTransition = { transparentDetailPopEnterTransition(feedback) },
        popExitTransition = { transparentDetailPopExitTransition(feedback) }
    ) {
        presentation.renderScene(this, Destinations.HeadphoneCalibration.route) {
            HeadphoneCalibrationScreen(onBack = { navController.popBackStack() })
        }
    }
}
