package moe.ouom.neriplayer.ui.screen.calibration

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.navigation.AppNavigationGraphPresentation
import moe.ouom.neriplayer.ui.navigation.miniplayer.MiniPlayerRevealOnPageChange
import moe.ouom.neriplayer.ui.navigation.transparentDetailEnterTransition
import moe.ouom.neriplayer.ui.navigation.transparentDetailExitTransition
import moe.ouom.neriplayer.ui.navigation.transparentDetailPopEnterTransition
import moe.ouom.neriplayer.ui.navigation.transparentDetailPopExitTransition
import moe.ouom.neriplayer.ui.screen.recognition.UnderFullPlayer
import moe.ouom.neriplayer.ui.viewmodel.calibration.HeadFitViewModel

/** 打开方位校准页的回调，由导航宿主提供 */
internal val LocalOpenHeadFit = compositionLocalOf<(() -> Unit)?> { null }

internal fun NavGraphBuilder.registerHeadFitRoute(navController: NavHostController, presentation: AppNavigationGraphPresentation) {
    val feedback = presentation.coherentFeedbackEnabled
    composable(
        route = Destinations.HeadFit.route,
        enterTransition = { transparentDetailEnterTransition(feedback) },
        exitTransition = { transparentDetailExitTransition(feedback) },
        popEnterTransition = { transparentDetailPopEnterTransition(feedback) },
        popExitTransition = { transparentDetailPopExitTransition(feedback) }
    ) {
        presentation.renderScene(this, Destinations.HeadFit.route) { HeadFitScreen(onBack = { navController.popBackStack() }) }
    }
}

/** 方位校准页：这里只管页面的来去，画面在 [HeadFitContent] */
@Composable
internal fun HeadFitScreen(onBack: () -> Unit) {
    val viewModel: HeadFitViewModel = viewModel { HeadFitViewModel() }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val onHeadphones by viewModel.onHeadphones.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    LifecycleStartEffect(viewModel) {
        // 转屏幕不算离开
        onStopOrDispose { if (activity?.isChangingConfigurations != true) viewModel.cancel() }
    }
    UnderFullPlayer(onCovered = viewModel::cancel, onUncovered = {})
    MiniPlayerRevealOnPageChange { state.round != null }
    KeepScreenOn(state.round != null)
    HeadFitContent(state, onHeadphones, remember(viewModel, onBack) { HeadFitActions(onBack, viewModel::start, viewModel::drag, viewModel::answer, viewModel::cancel) })
}
