package moe.ouom.neriplayer.ui.screen.calibration

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.spatial.fit.FitResult
import moe.ouom.neriplayer.core.player.spatial.fit.FitRound
import moe.ouom.neriplayer.ui.component.control.Slider
import moe.ouom.neriplayer.ui.haptic.HapticButton
import moe.ouom.neriplayer.ui.haptic.HapticTextButton
import moe.ouom.neriplayer.ui.viewmodel.calibration.HeadFitProblem
import moe.ouom.neriplayer.ui.viewmodel.calibration.HeadFitState

internal class HeadFitActions(
    val onBack: () -> Unit,
    val onStart: () -> Unit,
    val onDrag: (Float) -> Unit,
    /** 真表示左边 */
    val onAnswer: (Boolean) -> Unit,
    val onCancel: () -> Unit
)

/** 方位校准：把声音拖到耳边，再说它在哪边。画面不能透露答案 */
@Composable
internal fun HeadFitContent(state: HeadFitState, onHeadphones: Boolean, actions: HeadFitActions) = CalibrationLayout(
    topBar = { CalibrationTopBar(CoreCommonR.string.head_fit, actions.onBack) },
    stage = { size -> HeadFitStage(state, size.aspectRatio(1 / STAGE_SHAPE)) },
    words = { HeadFitWords(state, onHeadphones) },
    controls = { HeadFitControls(state, onHeadphones, actions) }
)

@Composable
private fun HeadFitWords(state: HeadFitState, onHeadphones: Boolean) = AnimatedContent(
    targetState = state to onHeadphones,
    // 换到下一次时只有数字在变，不用淡出淡入
    contentKey = { (now, worn) -> listOf(now.round != null, now.result, now.problem, worn) },
    transitionSpec = { (fadeIn(tween(240, delayMillis = 90)) togetherWith fadeOut(tween(110))).using(SizeTransform(clip = false)) },
    contentAlignment = Alignment.TopCenter,
    label = "head-fit-words",
    modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth()
) { (now, worn) ->
    val (round, result, problem) = Triple(now.round, now.result, now.problem)
    when {
        round != null -> RoundWords(round)
        result != null -> ResultWords(result)
        !worn -> Words(stringResource(CoreCommonR.string.calibration_connect), stringResource(CoreCommonR.string.head_fit_ready))
        problem != null -> ProblemWords(problem)
        else -> Words(stringResource(CoreCommonR.string.head_fit_desc), stringResource(CoreCommonR.string.head_fit_ready))
    }
}

@Composable
private fun RoundWords(round: FitRound) = Words(
    stringResource(CoreCommonR.string.head_fit_drag), stringResource(CoreCommonR.string.head_fit_drag_text), stringResource(CoreCommonR.string.head_fit_round, round.number, round.all)
)

@Composable
private fun ResultWords(result: FitResult) = when (result) {
    is FitResult.Fitted -> Words(stringResource(CoreCommonR.string.head_fit_done), fittedText(((result.head - 1) * 100).roundToInt()))
    FitResult.Unsteady -> Words(stringResource(CoreCommonR.string.head_fit_unsteady), stringResource(CoreCommonR.string.head_fit_unsteady_text), wrong = true)
    FitResult.Reversed -> Words(stringResource(CoreCommonR.string.head_fit_reversed), stringResource(CoreCommonR.string.head_fit_reversed_text), wrong = true)
}

@Composable
private fun fittedText(percent: Int): String = when {
    percent > 0 -> stringResource(CoreCommonR.string.head_fit_out, percent)
    percent < 0 -> stringResource(CoreCommonR.string.head_fit_in, abs(percent))
    else -> stringResource(CoreCommonR.string.head_fit_same)
}

@Composable
private fun ProblemWords(problem: HeadFitProblem) = when (problem) {
    HeadFitProblem.STOPPED -> Words(stringResource(CoreCommonR.string.head_fit_stopped), stringResource(CoreCommonR.string.head_fit_stopped_text), wrong = true)
    HeadFitProblem.NOT_SAVED -> Words(stringResource(CoreCommonR.string.calibration_not_saved), stringResource(CoreCommonR.string.calibration_not_saved_text), wrong = true)
}

@Composable
private fun HeadFitControls(state: HeadFitState, onHeadphones: Boolean, actions: HeadFitActions) = AnimatedContent(
    targetState = state,
    contentKey = { (it.round != null) to (it.result is FitResult.Fitted) },
    transitionSpec = { (fadeIn(tween(240, delayMillis = 90)) togetherWith fadeOut(tween(110))).using(SizeTransform(clip = false)) },
    contentAlignment = Alignment.BottomCenter,
    label = "head-fit-controls",
    modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth()
) { now ->
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            now.round != null -> RoundControls(now, actions)
            now.result is FitResult.Fitted -> {
                MainButton(CoreCommonR.string.action_done, enabled = true, actions.onBack)
                HapticTextButton(onClick = actions.onStart, enabled = onHeadphones) { Text(stringResource(CoreCommonR.string.calibration_again)) }
            }
            else -> MainButton(if (now == HeadFitState()) CoreCommonR.string.head_fit_start else CoreCommonR.string.spatial_model_retry, onHeadphones, actions.onStart)
        }
    }
}

@Composable
private fun RoundControls(now: HeadFitState, actions: HeadFitActions) {
    val drag = stringResource(CoreCommonR.string.head_fit_drag)
    Slider(now.at, actions.onDrag, Modifier.fillMaxWidth().semantics { contentDescription = drag })
    Text(
        stringResource(CoreCommonR.string.head_fit_side), Modifier.padding(top = 8.dp),
        if (now.moved) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleMedium
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SideButton(CoreCommonR.string.head_fit_left, now.moved) { actions.onAnswer(true) }
        SideButton(CoreCommonR.string.head_fit_right, now.moved) { actions.onAnswer(false) }
    }
    HapticTextButton(onClick = actions.onCancel) { Text(stringResource(CoreCommonR.string.action_cancel)) }
}

@Composable
private fun RowScope.SideButton(title: Int, enabled: Boolean, onClick: () -> Unit) =
    HapticButton(onClick = onClick, enabled = enabled, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text(stringResource(title)) }
